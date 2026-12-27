package com.swentao.lab;

import com.swentao.lab.runtime.LabRuntime;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** 单次命令行程序，无 Web 服务、数据库或自动配置模型 Bean。 */
@SpringBootApplication
public class AgentContextLabApplication implements CommandLineRunner, ExitCodeGenerator {
    private int exitCode;

    public static void main(String[] args) {
        int code;
        try (var context = SpringApplication.run(AgentContextLabApplication.class, args)) {
            code = SpringApplication.exit(context);
        }
        System.exit(code);
    }

    @Override
    public void run(String... args) {
        exitCode = new LabRuntime().run(args, System::getenv, System.out, System.err);
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }
}
