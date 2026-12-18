"""本地 HTML 提取开发工具；仅使用标准库，不调用模型或网络。"""
import argparse
import json
import re
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urljoin


class ChapterParser(HTMLParser):
    """按指定容器 ID 提取正文，排除脚本、样式、导航和广告节点。"""
    VOID = {"area", "base", "br", "col", "embed", "hr", "img", "input",
            "link", "meta", "param", "source", "track", "wbr"}

    def __init__(self, content_id="content"):
        super().__init__(convert_charrefs=True)
        self.content_id = content_id
        self.stack = []
        self.parts = []
        self.title = []
        self.next_url = ""
        self.matches = 0

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        classes = set(attrs.get("class", "").split())
        blocked = (bool(self.stack and self.stack[-1][2]) or
                   tag in {"script", "style", "nav"} or
                   bool(classes & {"ad", "advertisement", "ad-banner"}))
        inside = bool(self.stack and self.stack[-1][1])
        if attrs.get("id") == self.content_id:
            self.matches += 1
            inside = True
        if tag == "a" and ("next" in classes or "next" in attrs.get("rel", "").split()):
            self.next_url = attrs.get("href", "")
        if tag in {"p", "br", "div"} and inside and not blocked:
            self.parts.append("\n")
        if tag not in self.VOID:
            self.stack.append((tag, inside, blocked))

    def handle_startendtag(self, tag, attrs):
        self.handle_starttag(tag, attrs)
        if tag not in self.VOID:
            self.handle_endtag(tag)

    def handle_endtag(self, tag):
        if tag in {"p", "div"} and self.stack and self.stack[-1][1] and not self.stack[-1][2]:
            self.parts.append("\n")
        for index in range(len(self.stack) - 1, -1, -1):
            if self.stack[index][0] == tag:
                del self.stack[index:]
                break

    def handle_data(self, data):
        if not self.stack or self.stack[-1][2]:
            return
        if any(item[0] == "h1" for item in self.stack):
            self.title.append(data)
        if self.stack[-1][1]:
            self.parts.append(data)


def extract(html, base_url="", content_id="content"):
    parser = ChapterParser(content_id)
    parser.feed(html)
    parser.close()
    if parser.matches != 1:
        raise ValueError(f"正文容器 #{content_id} 应匹配 1 个，实际 {parser.matches} 个")
    paragraphs = [line.strip() for line in "".join(parser.parts).splitlines() if line.strip()]
    if not paragraphs:
        raise ValueError("正文为空，请检查容器 ID 或 HTML")
    return {"title": "".join(parser.title).strip(), "selector": f"#{content_id}",
            "paragraphs": paragraphs,
            "nextUrl": urljoin(base_url, parser.next_url) if parser.next_url else ""}


def _matches_compound(node, compound):
    """Match the intentionally small CSS subset supported by local preview."""
    tag = re.match(r"^[A-Za-z][\w-]*", compound)
    if tag and node["tag"].lower() != tag.group(0).lower():
        return False
    attrs = node["attrs"]
    for kind, name in re.findall(r"([#.])([\w-]+)", compound):
        if kind == "#" and attrs.get("id") != name:
            return False
        if kind == "." and name not in attrs.get("class", "").split():
            return False
    return bool(tag or re.search(r"[.#]", compound))


def _matches_selector(path, selector):
    """Match tag, id, class, and descendant selectors (no CSS execution)."""
    parts = selector.split()
    if not parts or not path or not _matches_compound(path[-1], parts[-1]):
        return False
    cursor = len(path) - 2
    for part in reversed(parts[:-1]):
        while cursor >= 0 and not _matches_compound(path[cursor], part):
            cursor -= 1
        if cursor < 0:
            return False
        cursor -= 1
    return True


class SelectorPreview(HTMLParser):
    """Extract a small, verifiable preview using model-returned CSS selectors."""
    VOID = ChapterParser.VOID
    SKIP_TAGS = {"script", "style", "nav", "noscript"}

    def __init__(self, rules):
        super().__init__(convert_charrefs=True)
        self.rules = rules
        self.content_selector = rules.get("contentSelector", "")
        self.paragraph_selector = rules.get("paragraphSelector", "")
        self.title_selector = rules.get("chapterTitle", "")
        self.next_selector = rules.get("nextContentUrl", "")
        self.exclude_selectors = rules.get("excludeSelectors", [])
        self.stack = []
        self.content_depth = None
        self.content_matches = 0
        self.paragraph_depth = None
        self.paragraph_parts = []
        self.paragraphs = []
        self.title_depth = None
        self.title_parts = []
        self.next_url = ""

    def handle_starttag(self, tag, attrs):
        node = {"tag": tag, "attrs": dict(attrs), "blocked": False}
        path = self.stack + [node]
        parent_blocked = bool(self.stack and self.stack[-1]["blocked"])
        excluded = any(_matches_selector(path, selector) for selector in self.exclude_selectors)
        node["blocked"] = parent_blocked or tag in self.SKIP_TAGS or excluded
        depth = len(path)

        if self.content_selector and _matches_selector(path, self.content_selector):
            self.content_matches += 1
            if self.content_depth is None:
                self.content_depth = depth
        if (self.title_selector and self.title_depth is None and
                _matches_selector(path, self.title_selector)):
            self.title_depth = depth
        if (self.next_selector and tag == "a" and
                _matches_selector(path, self.next_selector)):
            self.next_url = node["attrs"].get("href", "")

        inside_content = self.content_depth is not None and depth >= self.content_depth
        if (inside_content and self.paragraph_selector and self.paragraph_depth is None
                and not node["blocked"] and _matches_selector(path, self.paragraph_selector)):
            self.paragraph_depth = depth
            self.paragraph_parts = []
        if tag not in self.VOID:
            self.stack.append(node)

    def handle_startendtag(self, tag, attrs):
        self.handle_starttag(tag, attrs)
        if tag not in self.VOID:
            self.handle_endtag(tag)

    def handle_endtag(self, tag):
        for index in range(len(self.stack) - 1, -1, -1):
            if self.stack[index]["tag"] == tag:
                depth = index + 1
                if self.paragraph_depth == depth:
                    text = "".join(self.paragraph_parts).strip()
                    if text:
                        self.paragraphs.append(text)
                    self.paragraph_depth = None
                    self.paragraph_parts = []
                if self.title_depth == depth:
                    self.title_depth = None
                del self.stack[index:]
                if self.content_depth is not None and len(self.stack) < self.content_depth:
                    self.content_depth = None
                break

    def handle_data(self, data):
        if not self.stack or self.stack[-1]["blocked"]:
            return
        if self.paragraph_depth is not None and len(self.stack) >= self.paragraph_depth:
            self.paragraph_parts.append(data)
        if self.title_depth is not None and len(self.stack) >= self.title_depth:
            self.title_parts.append(data)

    def result(self):
        if self.paragraph_depth is not None:
            text = "".join(self.paragraph_parts).strip()
            if text:
                self.paragraphs.append(text)
        return {
            "title": "".join(self.title_parts).strip(),
            "contentSelector": self.content_selector,
            "paragraphs": self.paragraphs,
            "nextUrl": self.next_url,
            "contentMatches": self.content_matches,
        }


def extract_selected(html, base_url, rules):
    """Apply generated CSS selector rules locally for an honest preview."""
    parser = SelectorPreview(rules)
    parser.feed(html)
    parser.close()
    result = parser.result()
    if result["contentMatches"] != 1:
        raise ValueError(
            f"contentSelector {result['contentSelector']!r} matched "
            f"{result['contentMatches']} nodes; expected exactly one"
        )
    if not result["paragraphs"]:
        raise ValueError("paragraphSelector matched no text; review model rules")
    href = result["nextUrl"].strip()
    result["nextUrl"] = (
        urljoin(base_url, href) if href and href != "#" and not href.lower().startswith("javascript:") else ""
    )
    result.pop("contentMatches")
    return result


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--html", type=Path, default=Path(__file__).parent / "examples/site-chapter.html")
    cli.add_argument("--content-selector", default=".entry-content")
    cli.add_argument("--paragraph-selector", default=".entry-content p")
    cli.add_argument("--title-selector", default="h1")
    cli.add_argument("--next-selector", default="a.next_chapter")
    cli.add_argument("--base-url", default="https://shu9999.com/笔趣阁1/女生频道/730560/")
    args = cli.parse_args()
    print("NovelShell | HTML 提取开发测试")
    print("模式：本地 HTML 解析；此命令不调用模型 API")
    print(f"输入：{args.html.name}")
    rules = {
        "chapterTitle": args.title_selector,
        "contentSelector": args.content_selector,
        "paragraphSelector": args.paragraph_selector,
        "nextContentUrl": args.next_selector,
        "excludeSelectors": ["nav", ".single-meta"],
    }
    try:
        result = extract_selected(args.html.read_text(encoding="utf-8"), args.base_url, rules)
    except (OSError, ValueError) as error:
        cli.exit(1, f"提取失败：{error}\n")
    print(json.dumps(result, ensure_ascii=False, indent=2))
    print(f"解析完成：1 个正文容器，{len(result['paragraphs'])} 段文字")
    print("说明：默认 HTML 是目标站点正文页片段；本命令使用手动规则，不代表模型生成。")


if __name__ == "__main__":
    main()
