package com.fms.printtemplate;

import com.fms.common.file.PrivateFilePaths;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
class PrintTemplateImageStore {
    private static final Logger LOG = LoggerFactory.getLogger(PrintTemplateImageStore.class);
    private final Path root;

    PrintTemplateImageStore(@Value("${fms.files.private-root:${FMS_FILES_PRIVATE_ROOT:}}") String configuredRoot) {
        root = configuredRoot.isBlank() ? null : Path.of(configuredRoot).toAbsolutePath().normalize();
    }

    record Upload(byte[] data, String sha, String type, int width, int height) { }
    private record ImageInfo(String type, int width, int height) { }

    static Upload decode(MultipartFile file) {
        if (file == null || file.getSize() <= 0 || file.getSize() > PrintTemplateImage.MAX_BYTES)
            throw PrintTemplateImage.invalid();
        try (var input = file.getInputStream()) {
            byte[] bytes = input.readNBytes(PrintTemplateImage.MAX_BYTES + 1);
            if (bytes.length != file.getSize()) throw PrintTemplateImage.invalid();
            ImageInfo info = inspect(bytes, true);
            return new Upload(bytes, PrintTemplateImage.hexDigest(bytes), info.type(), info.width(), info.height());
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException failure) {
            throw PrintTemplateImage.invalid();
        }
    }

    private static ImageInfo inspect(byte[] bytes, boolean fullDecode) throws IOException {
        if (bytes.length < 12) throw PrintTemplateImage.invalid();
        String format;
        if (bytes[0] == (byte)0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
            && bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10
            && Arrays.equals(bytes, bytes.length-12, bytes.length, PNG_END, 0, PNG_END.length)) format = "png";
        else if (bytes[0] == (byte)0xff && bytes[1] == (byte)0xd8
            && bytes[bytes.length-2] == (byte)0xff && bytes[bytes.length-1] == (byte)0xd9) format = "jpeg";
        else throw PrintTemplateImage.invalid();

        var readers = ImageIO.getImageReadersByFormatName(format);
        if (!readers.hasNext()) throw PrintTemplateImage.unavailable();
        var reader = readers.next();
        try (var image = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(image, true, true);
            reader.addIIOReadWarningListener((source, warning) -> { throw PrintTemplateImage.invalid(); });
            int width = reader.getWidth(0), height = reader.getHeight(0);
            if (!validDimension(width) || !validDimension(height)) throw PrintTemplateImage.invalid();
            if (fullDecode) {
                var decoded = reader.read(0);
                if (decoded == null) throw PrintTemplateImage.invalid();
                try {
                    if (decoded.getWidth() != width || decoded.getHeight() != height) throw PrintTemplateImage.invalid();
                } finally {
                    decoded.flush();
                }
            }
            return new ImageInfo("image/" + format, width, height);
        } finally {
            reader.dispose();
        }
    }

    private static final byte[] PNG_END = {0,0,0,0,'I','E','N','D',(byte)0xae,0x42,0x60,(byte)0x82};

    private static boolean validDimension(int pixels) { return pixels > 0 && pixels <= 4096; }

    private static String draftKey(long tenant, long template, long actor, String id) {
        if (tenant <= 0 || template <= 0 || actor <= 0 || !PrintTemplateImage.validId(id))
            throw PrintTemplateImage.unavailable();
        return "print-template-images/drafts/" + tenant + "/" + template + "/" + actor + "/" + id + ".bin";
    }

    private static String versionKey(long tenant, String id, String sha) {
        if (tenant <= 0 || !PrintTemplateImage.validId(id) || sha == null || !sha.matches("[a-f0-9]{64}"))
            throw PrintTemplateImage.unavailable();
        return "print-template-images/versions/" + tenant + "/" + id + "/" + sha + ".bin";
    }

    /** 同一企业、模板、编辑者和原件唯一。身份作为独立路径段另行核对。 */
    private static String draftId(long tenant, long template, long actor, String sha) {
        String identity = "print-template-image/v1/" + tenant + "/" + template + "/" + actor + "/" + sha;
        byte[] digest = PrintTemplateImage.digest(identity.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        digest[6] = (byte) ((digest[6] & 15) | 0x80);
        digest[8] = (byte) ((digest[8] & 63) | 0x80);
        var id = java.nio.ByteBuffer.wrap(digest);
        return new java.util.UUID(id.getLong(), id.getLong()).toString();
    }

    PrintTemplateImage stage(long tenant, long template, long actor, Upload upload) {
        String id = draftId(tenant, template, actor, upload.sha());
        String key = draftKey(tenant, template, actor, id);
        writeImmutable(key, upload.data());
        return new PrintTemplateImage(id, upload.sha(), upload.type(), upload.width(), upload.height(), upload.data().length);
    }

    private Upload read(String key) {
        if (root == null) throw PrintTemplateImage.unavailable();
        try {
            Path file = PrivateFilePaths.existingFile(root, key);
            long size = Files.size(file);
            if (size <= 0 || size > PrintTemplateImage.MAX_BYTES) throw PrintTemplateImage.unavailable();
            byte[] actual = PrivateFilePaths.readExact(root, key, (int)size);
            var info = inspect(actual, false);
            return new Upload(actual, PrintTemplateImage.hexDigest(actual), info.type(), info.width(), info.height());
        } catch (IOException | SecurityException | IllegalArgumentException | IndexOutOfBoundsException
                 | com.fms.common.exception.BusinessException failure) {
            throw PrintTemplateImage.unavailable();
        }
    }

    PrintTemplateImage.Content readDraft(long tenant, long template, long actor, String id) {
        var draft = checkedDraft(tenant, template, actor, id);
        return new PrintTemplateImage.Content(draft.type(), draft.data());
    }

    private Upload checkedDraft(long tenant, long template, long actor, String id) {
        var draft = read(draftKey(tenant, template, actor, id));
        if (!draftId(tenant, template, actor, draft.sha()).equals(id)) throw PrintTemplateImage.unavailable();
        return draft;
    }

    void freezeDraft(long tenant, long template, long actor, String id, String sha) {
        var draft = checkedDraft(tenant, template, actor, id);
        if (!draft.sha().equals(sha)) throw PrintTemplateImage.unavailable();
        writeImmutable(versionKey(tenant, id, sha), draft.data());
    }

    PrintTemplateImage.Content readVersion(long tenant, String id, String sha) {
        var content = read(versionKey(tenant, id, sha));
        if (!sha.equals(content.sha())) throw PrintTemplateImage.unavailable();
        return new PrintTemplateImage.Content(content.type(), content.data());
    }

    /** 历史原件与草稿分开保全。对象先完整落盘，再由模板版本和同事务审计决定是否已正式采用。 */
    private void writeImmutable(String key, byte[] bytes) {
        if (root == null) throw PrintTemplateImage.unavailable();
        Path stage = null;
        try {
            Path target = PrivateFilePaths.forCreation(root, key);
            stage = Files.createTempFile(target.getParent(), ".image-", ".tmp");
            try (var output = FileChannel.open(stage, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                var data = java.nio.ByteBuffer.wrap(bytes);
                while (data.hasRemaining()) output.write(data);
                output.force(true);
            }
            try {
                Files.createLink(target, stage);
            } catch (FileAlreadyExistsException existing) {
                // 同范围重试只能回用已完整发布的同一原件。
            }
            if (!Arrays.equals(PrivateFilePaths.readExact(root, key, bytes.length), bytes))
                throw PrintTemplateImage.unavailable();
        } catch (IOException | UnsupportedOperationException | SecurityException failure) {
            throw PrintTemplateImage.unavailable();
        } finally {
            if (stage != null) {
                try { Files.deleteIfExists(stage); }
                catch (IOException | SecurityException failure) { LOG.warn("打印模板图片暂存清理未完成"); }
            }
        }
    }
}
