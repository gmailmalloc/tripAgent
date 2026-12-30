package trip;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import trip.infrastructure.llm.ModelConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModelConfigTest {
    @Test void overridesAndUrlSafety(@TempDir Path dir) throws Exception {
        Path env=dir.resolve(".env");
        Files.writeString(env,"export TRIP_MODEL=\"demo\" # terminal\n" +
                "TRIP_API_KEY='local-only'\n" +
                "TRIP_BASE_URL=https://gateway.invalid/\n");
        ModelConfig config=ModelConfig.load(env,Map.of());
        assertEquals("demo",config.getModel());
        assertEquals("https://gateway.invalid/v1/chat/completions",config.getEndpoint().toString());
        assertFalse(config.toString().contains("local-only"));
        ModelConfig second=ModelConfig.load(env,Map.of("TRIP_BASE_URL","http://localhost:9026/chat/v1/",
                "TRIP_API_KEY","override","TRIP_MODEL","foo"));
        assertEquals("http://localhost:9026/chat/v1/chat/completions",second.getEndpoint().toString());
        assertEquals("override",second.getKey());
        assertEquals("foo",second.getModel());
        assertThrows(BizException.class,()->ModelConfig.load(env,Map.of("TRIP_API_KEY","")));
        assertThrows(BizException.class,()->ModelConfig.load(env,Map.of("TRIP_BASE_URL","http://other.invalid")));
        assertThrows(BizException.class,()->ModelConfig.load(env,Map.of("TRIP_BASE_URL","https://bad:secret@host.invalid")));
    }
}
