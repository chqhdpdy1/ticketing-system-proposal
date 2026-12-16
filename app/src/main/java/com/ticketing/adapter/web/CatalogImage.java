package com.ticketing.adapter.web;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Decode only the two supported raster formats. Never serve uploaded files verbatim. */
record CatalogImage(String type, byte[] bytes) {
    private static final int MAX_BYTES = 1_048_576;
    private static final int MAX_SIDE = 1200;
    private static final String JPEG = "data:image/jpeg;base64,";
    private static final String PNG = "data:image/png;base64,";

    static CatalogImage parse(String dataUrl) {
        if (dataUrl == null || dataUrl.isEmpty()) return null;
        String prefix = dataUrl.startsWith(JPEG) ? JPEG : dataUrl.startsWith(PNG) ? PNG : null;
        if (prefix == null || dataUrl.length() - prefix.length() > 4 * ((MAX_BYTES + 2) / 3))
            throw invalid();
        String format = prefix.equals(JPEG) ? "jpeg" : "png";
        try {
            byte[] data = Base64.getDecoder().decode(dataUrl.substring(prefix.length()));
            if (data.length == 0 || data.length > MAX_BYTES) throw invalid();
            BufferedImage image = read(data, format);
            return new CatalogImage("image/" + format, encode(image, format));
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException badImage) {
            throw invalid();
        }
    }

    private static BufferedImage read(byte[] data, String format) throws IOException {
        var reader = ImageIO.getImageReadersByFormatName(format).next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            reader.setInput(input, true, true);
            int width = reader.getWidth(0), height = reader.getHeight(0);
            if (width < 1 || height < 1 || width > MAX_SIDE || height > MAX_SIDE) throw invalid();
            var source = reader.read(0);
            // Copy only pixels, discarding metadata, profiles and EXIF location information.
            var image = new BufferedImage(width, height, format.equals("png")
                ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try { graphics.drawImage(source, 0, 0, null); }
            finally { graphics.dispose(); }
            return image;
        } finally { reader.dispose(); }
    }

    private static byte[] encode(BufferedImage image, String format) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName(format).next();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            var options = writer.getDefaultWriteParam();
            if (format.equals("jpeg")) {
                options.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
                options.setCompressionQuality(0.91f);
            }
            writer.write(null, new javax.imageio.IIOImage(image, null, null), options);
        } finally { writer.dispose(); }
        return bytes.toByteArray();
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
            "사진은 긴 쪽이 1,200픽셀 이하인 1MB 이내의 JPG 또는 PNG 파일을 사용하세요.");
    }
}
