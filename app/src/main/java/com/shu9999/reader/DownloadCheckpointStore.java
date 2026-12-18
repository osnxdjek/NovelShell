package com.shu9999.reader;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Durable per-book download state; each chapter is committed atomically. */
public final class DownloadCheckpointStore {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAGIC = 0x53504331;
    private static final int MAX_FIELD_BYTES = 5 * 1024 * 1024;

    public static final class ChapterResult {
        public final String title;
        public final String content;
        public final boolean success;

        ChapterResult(String title, String content, boolean success) {
            this.title = title;
            this.content = content;
            this.success = success;
        }
    }

    private final File directory;
    private final File manifestFile;

    public DownloadCheckpointStore(File directory) {
        if (directory == null) throw new IllegalArgumentException("directory is null");
        this.directory = directory;
        this.manifestFile = new File(directory, "task.properties");
    }

    public File getDirectory() {
        return directory;
    }

    public synchronized boolean exists() {
        return manifestFile.isFile();
    }

    public synchronized Properties readManifest() throws IOException {
        Properties properties = new Properties();
        if (!manifestFile.isFile()) return properties;
        FileInputStream input = new FileInputStream(manifestFile);
        try {
            properties.load(input);
        } finally {
            input.close();
        }
        return properties;
    }

    public synchronized void writeManifest(Properties properties) throws IOException {
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("cannot create checkpoint directory");
        }
        File temporary = new File(directory, "task.properties.tmp");
        FileOutputStream output = new FileOutputStream(temporary, false);
        try {
            properties.store(output, null);
            output.getFD().sync();
        } finally {
            output.close();
        }
        replaceAtomically(temporary, manifestFile);
    }

    public synchronized void saveChapter(int index, String title, String content, boolean success)
            throws IOException {
        if (index < 1) throw new IllegalArgumentException("chapter index must be positive");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("cannot create checkpoint directory");
        }
        File target = chapterFile(index);
        File temporary = new File(directory, target.getName() + ".tmp");
        FileOutputStream fileOutput = new FileOutputStream(temporary, false);
        DataOutputStream output = new DataOutputStream(new BufferedOutputStream(fileOutput));
        try {
            output.writeInt(MAGIC);
            output.writeBoolean(success);
            writeString(output, title == null ? "" : title);
            writeString(output, content == null ? "" : content);
            output.flush();
            fileOutput.getFD().sync();
            output.close();
            output = null;
        } finally {
            if (output != null) output.close();
        }
        replaceAtomically(temporary, target);
    }

    public synchronized ChapterResult readChapter(int index) {
        if (index < 1) return null;
        File file = chapterFile(index);
        if (!file.isFile()) return null;
        DataInputStream input = null;
        try {
            input = new DataInputStream(new BufferedInputStream(new FileInputStream(file)));
            if (input.readInt() != MAGIC) return null;
            boolean success = input.readBoolean();
            String title = readString(input);
            String content = readString(input);
            if (input.read() != -1) return null;
            return new ChapterResult(title, content, success);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (input != null) try { input.close(); } catch (IOException ignored) { }
        }
    }

    public synchronized List<Integer> completedIndices(int total) {
        ArrayList<Integer> result = new ArrayList<>();
        for (int index = 1; index <= total; index++) {
            ChapterResult chapter = readChapter(index);
            if (chapter != null && chapter.success) result.add(index - 1);
        }
        return result;
    }

    public synchronized int successfulCount(int total) {
        int count = 0;
        for (int index = 1; index <= total; index++) {
            ChapterResult chapter = readChapter(index);
            if (chapter != null && chapter.success) count++;
        }
        return count;
    }

    public synchronized int failedCount(int total) {
        int count = 0;
        for (int index = 1; index <= total; index++) {
            ChapterResult chapter = readChapter(index);
            if (chapter != null && !chapter.success) count++;
        }
        return count;
    }

    /** Writes chapters in the supplied order without taking ownership of output. */
    public synchronized int writeOrderedBody(OutputStream output, List<String> chapterTitles)
            throws IOException {
        if (output == null) throw new IllegalArgumentException("output is null");
        if (chapterTitles == null) throw new IllegalArgumentException("chapterTitles is null");
        int successful = 0;
        for (int offset = 0; offset < chapterTitles.size(); offset++) {
            String title = chapterTitles.get(offset);
            writeUtf8(output, title == null ? "" : title);
            writeUtf8(output, "\n");

            ChapterResult chapter = readChapter(offset + 1);
            if (chapter == null) {
                writeUtf8(output, "[本章尚未下载]");
            } else if (!chapter.success) {
                writeUtf8(output, "[本章抓取失败]");
            } else {
                writeUtf8(output, chapter.content);
                successful++;
            }
            writeUtf8(output, "\n");
            if (offset + 1 < chapterTitles.size()) writeUtf8(output, "\n");
        }
        return successful;
    }

    public synchronized boolean hasPending(int total) {
        return successfulCount(total) < total;
    }

    public synchronized void delete() {
        deleteTree(directory);
    }

    private File chapterFile(int index) {
        return new File(directory, String.format(java.util.Locale.ROOT, "chapter-%06d.bin", index));
    }

    private static void writeString(DataOutputStream output, String value) throws IOException {
        byte[] bytes = value.getBytes(UTF8);
        if (bytes.length > MAX_FIELD_BYTES) throw new IOException("checkpoint field too large");
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static String readString(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > MAX_FIELD_BYTES) throw new IOException("invalid checkpoint field length");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        return new String(bytes, UTF8);
    }

    private static void replaceAtomically(File temporary, File target) throws IOException {
        if (!temporary.renameTo(target)) {
            throw new IOException("cannot commit checkpoint file");
        }
    }

    private static void writeUtf8(OutputStream output, String value) throws IOException {
        output.write(value.getBytes(UTF8));
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }
}
