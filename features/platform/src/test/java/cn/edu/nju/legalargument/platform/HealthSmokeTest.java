package cn.edu.nju.legalargument.platform;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 骨架冒烟：健康检查、关联号、错误外壳（来源：contracts/platform/api-conventions.json 与 errors.json）。 */
@SpringBootTest
@AutoConfigureMockMvc
class HealthSmokeTest {

  private static final String CORRELATION = "X-Correlation-Id";

  @Autowired private MockMvc mvc;

  @Test
  void healthReturnsUpAndSetsCorrelationId() throws Exception {
    mvc.perform(get("/api/v1/health"))
        .andExpect(status().isOk())
        .andExpect(header().exists(CORRELATION))
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components.authentication", notNullValue()));
  }

  @Test
  void echoesIncomingCorrelationId() throws Exception {
    mvc.perform(get("/api/v1/health").header(CORRELATION, "corr-smoke-1"))
        .andExpect(header().string(CORRELATION, "corr-smoke-1"));
  }

  @Test
  void unknownRouteReturns404NotVisibleEnvelope() throws Exception {
    mvc.perform(get("/api/v1/annotation/does-not-exist"))
        .andExpect(status().isNotFound())
        .andExpect(header().exists(CORRELATION))
        .andExpect(jsonPath("$.error.code").value("NOT_VISIBLE"))
        .andExpect(jsonPath("$.error.correlationId", notNullValue()));
  }

  @Test
  void wrongMethodReturns405MethodNotAllowedEnvelope() throws Exception {
    mvc.perform(post("/api/v1/health"))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"));
  }
}
