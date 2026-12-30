package trip;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.boot.web.context.WebServerPortFileWriter;
import trip.infrastructure.mcp.TicketMcp;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 运行时入口。同一个程序既可启动旅行助手服务，也可作为独立的 MCP 票务子进程。
 */
@SpringBootApplication(scanBasePackages = "trip.bootstrap", proxyBeanMethods = false)
public class Main {
    /**
     * 先识别启动模式。票务子进程直接处理协议消息，普通启动才进入 Spring Boot。
     */
    public static void main(String[] args) throws Exception {
        configureConsole();
        /*
         * MCP 子进程的标准输出只能出现 JSON-RPC，不能启动容器或读取凭据。
         */
        if (args.length == 1 && "--ticket-mcp".equals(args[0])) {
            TicketMcp.main(new String[0]);
            return;
        }
        runtimeApplication().run(args);
    }

    private static void configureConsole() {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
    }

    /**
     * 设置运行目录。启动器提供端口文件时，等 Web 服务启动后把实际监听端口写回。
     */
    private static SpringApplication runtimeApplication() {
        SpringApplication app = new SpringApplication(Main.class);
        app.setDefaultProperties(Map.of("trip.home", runtimeHome().toString()));
        String portFile = System.getenv("TRIP_PORT_FILE");
        if (portFile != null && !portFile.isBlank()) app.addListeners(new WebServerPortFileWriter(portFile));
        return app;
    }

    /**
     * 从项目根目录、运行时目录或子模块启动时，尽量定位到同一个运行目录。
     */
    static Path runtimeHome() {
        Path cwd = Path.of("").toAbsolutePath();
        if (Files.isDirectory(cwd.resolve("agent-runtime"))) return cwd.resolve("agent-runtime");
        if (Files.isDirectory(cwd.resolve("trip-start"))) return cwd;
        if (Files.isDirectory(cwd.resolve("../trip-start"))) return cwd.getParent();
        Path dir = new ApplicationHome(Main.class).getDir().toPath();
        return dir.endsWith("target") ? dir.getParent() : cwd;
    }
}
