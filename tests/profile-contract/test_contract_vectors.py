"""Offline reference vectors for the SiteProfile v1/v2 contract.

These standard-library checks keep the schema/example constraints explicit; the
Android app's authoritative checks remain in SiteProfileValidator.java.
Run with: python3 -m unittest discover -s tests/profile-contract -p 'test_*.py'
"""

import copy
import json
import pathlib
import re
import unittest
from urllib.parse import urlsplit


ROOT = pathlib.Path(__file__).resolve().parents[2]
SCHEMA = json.loads((ROOT / "site-profile.schema.json").read_text(encoding="utf-8"))
EXAMPLE = json.loads((ROOT / "examples/site-profile.json").read_text(encoding="utf-8"))

ROOT_V1 = {"schema_version", "site", "book", "catalog", "chapter", "sample"}
ROOT_V2 = ROOT_V1 | {"download"}
ORIGIN_RE = re.compile(
    r"^https://[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*"
    r"(?::(?!443$)(?:[1-9][0-9]{0,3}|[1-5][0-9]{4}|6[0-4][0-9]{3}|65[0-4][0-9]{2}|655[0-2][0-9]|6553[0-5]))?$"
)
def valid_selector(value):
    if not isinstance(value, str) or len(value) > 256:
        return False
    if not value:
        return True
    if value.strip() != value or any(ch in value for ch in "\t\r\n"):
        return False
    compounds = value.split(" ")
    if len(compounds) > 5:
        return False
    tokens = 0
    for compound in compounds:
        pos = 0
        match = re.match(r"[A-Za-z][A-Za-z0-9_-]*", compound)
        if match:
            pos = match.end()
            tokens += 1
        while pos < len(compound):
            marker = compound[pos]
            if marker not in "#.":
                return False
            pos += 1
            match = re.match(r"[A-Za-z_][A-Za-z0-9_-]*", compound[pos:])
            if not match:
                return False
            pos += match.end()
            tokens += 1
        if pos == 0:
            return False
    return tokens <= 10


def allowed_origin(value):
    if not isinstance(value, str) or not ORIGIN_RE.fullmatch(value):
        return False
    try:
        parsed = urlsplit(value)
        return parsed.path == parsed.query == parsed.fragment == "" and parsed.username is None and parsed.password is None
    except ValueError:
        return False


def validate_reference(profile):
    if not isinstance(profile, dict) or type(profile.get("schema_version")) is not int:
        return False
    version = profile["schema_version"]
    if version not in (1, 2) or set(profile) != (ROOT_V1 if version == 1 else ROOT_V2):
        return False
    site, book, catalog, chapter, sample = (profile.get(key) for key in ("site", "book", "catalog", "chapter", "sample"))
    if not all(isinstance(value, dict) for value in (site, book, catalog, chapter, sample)):
        return False
    if set(site) != {"name", "home_url", "allowed_origins"} or set(book) != {"title", "author", "description", "catalog_url"}:
        return False
    if set(catalog) != {"container", "item", "title", "url", "next_page"}:
        return False
    if set(chapter) != {"title", "content", "paragraph", "previous", "next", "exclude"}:
        return False
    if set(sample) != {"page_url", "page_type"} or not isinstance(site["name"], str) or not site["name"].strip():
        return False
    origins = site["allowed_origins"]
    if not isinstance(origins, list) or not (1 <= len(origins) <= 8) or len(set(origins)) != len(origins):
        return False
    if not all(allowed_origin(value) for value in origins):
        return False
    for url in (site["home_url"], sample["page_url"]):
        try:
            parsed = urlsplit(url)
            port = parsed.port
            host = parsed.hostname
            origin = f"https://{host.lower()}" + (f":{port}" if port not in (None, 443) else "")
        except (TypeError, ValueError):
            return False
        if parsed.scheme.lower() != "https" or host is None or origin not in origins or parsed.username is not None or parsed.password is not None:
            return False
    for fields in (book, catalog, chapter):
        values = [value for key, value in fields.items() if key != "exclude"]
        if not all(valid_selector(value) for value in values if isinstance(value, str)):
            return False
        if any(not isinstance(value, str) for value in values):
            return False
    if not isinstance(chapter["exclude"], list) or len(chapter["exclude"]) > 32:
        return False
    if any(not valid_selector(value) for value in chapter["exclude"]):
        return False
    if sample["page_type"] not in ("book", "catalog", "chapter"):
        return False
    if sample["page_type"] == "chapter" and not chapter["title"].strip() or sample["page_type"] == "chapter" and not chapter["content"].strip():
        return False
    if sample["page_type"] == "book" and not book["title"].strip():
        return False
    if sample["page_type"] == "catalog" and not all(catalog[key].strip() for key in ("item", "title", "url")):
        return False
    if version == 2:
        if sample["page_type"] != "chapter":
            return False
        download = profile["download"]
        if not isinstance(download, dict) or set(download) != {"enabled", "catalog_url", "max_catalog_pages", "max_chapters"}:
            return False
        if type(download["enabled"]) is not bool or not valid_selector(download["catalog_url"]):
            return False
        if type(download["max_catalog_pages"]) is not int or not 1 <= download["max_catalog_pages"] <= 200:
            return False
        if type(download["max_chapters"]) is not int or not 1 <= download["max_chapters"] <= 20000:
            return False
        if download["enabled"] and not all(catalog[key].strip() for key in ("item", "title", "url")):
            return False
    return True


class SiteProfileContractVectors(unittest.TestCase):
    def test_schema_models_v1_and_v2_without_unknown_root_fields(self):
        self.assertEqual(SCHEMA["$schema"], "https://json-schema.org/draft/2020-12/schema")
        self.assertEqual(SCHEMA["oneOf"], [{"$ref": "#/$defs/profileV1"}, {"$ref": "#/$defs/profileV2"}])
        self.assertIs(SCHEMA["$defs"]["profileV1"]["unevaluatedProperties"], False)
        self.assertIs(SCHEMA["$defs"]["profileV2"]["unevaluatedProperties"], False)
        self.assertEqual(SCHEMA["$defs"]["profileV2"]["allOf"][1]["required"], ["download"])
        download = SCHEMA["$defs"]["profileV2"]["allOf"][1]["properties"]["download"]
        self.assertEqual(download["required"], ["enabled", "catalog_url", "max_catalog_pages", "max_chapters"])
        self.assertEqual((download["properties"]["max_catalog_pages"]["minimum"], download["properties"]["max_catalog_pages"]["maximum"]), (1, 200))
        self.assertEqual((download["properties"]["max_chapters"]["minimum"], download["properties"]["max_chapters"]["maximum"]), (1, 20000))
        v2 = SCHEMA["$defs"]["profileV2"]["allOf"][1]["properties"]
        self.assertEqual(v2["sample"]["properties"]["page_type"]["const"], "chapter")
        self.assertEqual(v2["chapter"]["properties"]["title"]["$ref"], "#/$defs/nonEmptySelector")
        self.assertEqual(v2["chapter"]["properties"]["content"]["$ref"], "#/$defs/nonEmptySelector")
        self.assertEqual(SCHEMA["$defs"]["profileBase"]["properties"]["chapter"]["properties"]["paragraph"]["$ref"], "#/$defs/selector")

    def test_fictional_v2_example_is_complete_and_valid(self):
        self.assertTrue(validate_reference(EXAMPLE))
        self.assertEqual(EXAMPLE["sample"]["page_type"], "chapter")
        self.assertEqual(EXAMPLE["chapter"]["paragraph"], "")
        self.assertEqual(EXAMPLE["catalog"]["item"], EXAMPLE["catalog"]["title"])
        self.assertEqual(EXAMPLE["catalog"]["item"], EXAMPLE["catalog"]["url"])

    def test_v1_legacy_profile_without_download_remains_valid(self):
        profile = copy.deepcopy(EXAMPLE)
        profile["schema_version"] = 1
        profile.pop("download")
        self.assertTrue(validate_reference(profile))
        profile["download"] = copy.deepcopy(EXAMPLE["download"])
        self.assertFalse(validate_reference(profile))

    def test_v2_requires_download_and_chapter_sample(self):
        profile = copy.deepcopy(EXAMPLE)
        profile.pop("download")
        self.assertFalse(validate_reference(profile))
        profile = copy.deepcopy(EXAMPLE)
        profile["sample"]["page_type"] = "book"
        self.assertFalse(validate_reference(profile))
        for key in ("title", "content"):
            profile = copy.deepcopy(EXAMPLE)
            profile["chapter"][key] = ""
            self.assertFalse(validate_reference(profile), key)

    def test_v1_keeps_page_type_requirements_and_empty_paragraph(self):
        profile = copy.deepcopy(EXAMPLE)
        profile["schema_version"] = 1
        profile.pop("download")
        profile["sample"]["page_type"] = "book"
        profile["chapter"]["title"] = ""
        profile["chapter"]["content"] = ""
        self.assertTrue(validate_reference(profile))
        profile["book"]["title"] = ""
        self.assertFalse(validate_reference(profile))

    def test_enabled_download_requires_catalog_selectors(self):
        for key in ("item", "title", "url"):
            profile = copy.deepcopy(EXAMPLE)
            profile["catalog"][key] = ""
            self.assertFalse(validate_reference(profile), key)
            profile["download"]["enabled"] = False
            self.assertTrue(validate_reference(profile), key)
        profile = copy.deepcopy(EXAMPLE)
        profile["download"]["catalog_url"] = ""
        self.assertTrue(validate_reference(profile))

    def test_unknown_fields_and_invalid_origins_are_rejected(self):
        profile = copy.deepcopy(EXAMPLE)
        profile["download"]["extra"] = True
        self.assertFalse(validate_reference(profile))
        profile = copy.deepcopy(EXAMPLE)
        profile["unexpected"] = "field"
        self.assertFalse(validate_reference(profile))
        for origin in ("http://novel.example", "https://user@novel.example", "https://novel.example/path", "https://novel.example:443"):
            profile = copy.deepcopy(EXAMPLE)
            profile["site"]["allowed_origins"] = [origin]
            profile["site"]["home_url"] = origin + "/"
            profile["sample"]["page_url"] = origin + "/chapter/1"
            self.assertFalse(validate_reference(profile), origin)

    def test_download_bounds_and_paragraph_empty(self):
        profile = copy.deepcopy(EXAMPLE)
        profile["chapter"]["paragraph"] = ""
        self.assertTrue(validate_reference(profile))
        for key, value in (("max_catalog_pages", 0), ("max_catalog_pages", 201), ("max_chapters", 0), ("max_chapters", 20001)):
            invalid = copy.deepcopy(EXAMPLE)
            invalid["download"][key] = value
            self.assertFalse(validate_reference(invalid), (key, value))


if __name__ == "__main__":
    unittest.main()
