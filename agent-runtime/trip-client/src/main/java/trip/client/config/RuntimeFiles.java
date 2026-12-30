package trip.client.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/**
 * 教学版支持外置资源。文件名只来自程序，在初始化时读取。
 */
public final class RuntimeFiles {
    private RuntimeFiles() {}

    /**
     * 优先读取外置配置、提示词或模拟目录，缺少对应文件时使用内置资源。
     */
    public static String read(String name) {
        Path override = overrideFile(name);
        if (override == null) return defaults(name);
        try {
            return new String(Files.readAllBytes(override), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取 " + name, failure);
        }
    }

    /**
     * 仅在设置了 TRIP_CONFIG_DIR 且目标文件存在时采用外置版本。
     */
    private static Path overrideFile(String name) {
        String directory = System.getenv("TRIP_CONFIG_DIR");
        if (directory == null || directory.trim().isEmpty()) return null;
        Path file = Paths.get(directory).resolve(name);
        return Files.exists(file) ? file : null;
    }

    /**
     * 直接从类路径加载 UTF-8 资源，供应用获取未经外部覆盖的默认配置。
     */
    public static String defaults(String name) {
        try (InputStream stream = RuntimeFiles.class.getResourceAsStream("/" + name)) {
            if (stream == null) throw new IllegalStateException("缺少资源 " + name);
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = stream.read(buffer)) != -1;) bytes.write(buffer, 0, n);
            return bytes.toString(StandardCharsets.UTF_8.name());
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取 " + name, failure);
        }
    }
}
