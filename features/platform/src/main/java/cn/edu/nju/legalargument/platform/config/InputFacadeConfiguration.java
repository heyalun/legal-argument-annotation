package cn.edu.nju.legalargument.platform.config;

import cn.edu.nju.legalargument.input.InMemoryInputPlatformFacade;
import cn.edu.nju.legalargument.input.InMemoryTeachingPracticeFacade;
import cn.edu.nju.legalargument.input.InputPlatformFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 平台作为唯一可执行制品装配输入域门面：默认使用内存实现；
 * 输入域后续提供正式实现时由容器内既有 Bean 接管，平台与输入域共用同一门面实例。
 */
@Configuration
public class InputFacadeConfiguration {

  @Bean
  @ConditionalOnMissingBean(InputPlatformFacade.class)
  public InputPlatformFacade inputPlatformFacade() {
    return new InMemoryInputPlatformFacade();
  }

  @Bean
  @ConditionalOnMissingBean(TeachingPracticeFacade.class)
  public TeachingPracticeFacade teachingPracticeFacade() {
    return new InMemoryTeachingPracticeFacade();
  }
}
