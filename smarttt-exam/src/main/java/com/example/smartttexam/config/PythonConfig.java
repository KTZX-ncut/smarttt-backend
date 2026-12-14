package com.example.smartttexam.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import javax.annotation.PostConstruct;

/**
 * Python环境配置，将application.properties中的python.path设为系统属性
 */
@Configuration
public class PythonConfig {

    @Value("${python.path:python}")
    private String pythonPath;

    @PostConstruct
    public void init() {
        // 显式VM参数优先；默认python交给Runner选择，避免覆盖本机解释器自动发现。
        String existing = System.getProperty("python.path");
        if (existing != null && !existing.trim().isEmpty()) return;
        if (pythonPath != null && !pythonPath.trim().isEmpty()
                && !"python".equalsIgnoreCase(pythonPath.trim())) {
            System.setProperty("python.path", pythonPath.trim());
        }
    }
}
