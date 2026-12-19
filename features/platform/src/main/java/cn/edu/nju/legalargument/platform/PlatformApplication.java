package cn.edu.nju.legalargument.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 单制品入口（设计 V5.0 ADR-01：分层模块化单体）。
 *
 * <p>扫描根包为 {@code cn.edu.nju.legalargument}，各域在自有包下声明 Controller 即可被挂到
 * {@code /api/v1/annotation/**} 与 {@code /api/v1/teaching/**}（契约 {@code contracts/platform/api-conventions.json}）。
 */
@SpringBootApplication(scanBasePackages = "cn.edu.nju.legalargument")
public class PlatformApplication {

  public static void main(String[] args) {
    SpringApplication.run(PlatformApplication.class, args);
  }
}
