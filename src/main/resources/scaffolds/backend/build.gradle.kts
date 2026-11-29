plugins {
    java
    id("org.springframework.boot") version "{{springBootVersion}}"
    id("io.spring.dependency-management") version "{{dependencyManagementVersion}}"
    id("com.diffplug.spotless") version "8.12.0"{{jacocoPlugin}}
}

group = "com.example"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of({{javaVersion}})
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    // OpenAPI docs and Swagger UI (/swagger-ui.html, /v3/api-docs); 3.x is the Boot 4 line.
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.1")
    // git-agent:optional start — there just in case; git-agent removes the ones the app doesn't
    // use once it builds (git-agent#28). Only starters that do nothing until code uses them.
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("org.springframework.boot:spring-boot-starter-aspectj")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation("org.apache.commons:commons-lang3")
    // git-agent:optional end
    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")
    testCompileOnly("org.projectlombok:lombok")
    testAnnotationProcessor("org.projectlombok:lombok")
    runtimeOnly("com.h2database:h2")
    // Boot 4 splits the test slices into modules: @WebMvcTest/@AutoConfigureMockMvc and
    // @DataJpaTest each come with their own test starter (both include spring-boot-starter-test).
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// google-java-format: every build reformats the code first; nothing fails on formatting.
spotless {
    isEnforceCheck = false
    java {
        target("src/*/java/**/*.java")
        googleJavaFormat()
        removeUnusedImports()
        // A file google-java-format can't parse is left as it is, so javac reports what's wrong
        // with it, line and all (run 67: Spotless's "L1 … class expected" stalled two rounds).
        suppressLintsFor { step = "google-java-format" }
        suppressLintsFor { step = "removeUnusedImports" }
    }
}

tasks.compileJava { dependsOn(tasks.spotlessApply) }
{{coverageGate}}
