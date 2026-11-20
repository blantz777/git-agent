plugins {
    java
    id("org.springframework.boot") version "{{springBootVersion}}"
    id("io.spring.dependency-management") version "{{dependencyManagementVersion}}"
    id("com.diffplug.spotless") version "8.10.4"{{jacocoPlugin}}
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
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")
    testCompileOnly("org.projectlombok:lombok")
    testAnnotationProcessor("org.projectlombok:lombok")
    runtimeOnly("com.h2database:h2")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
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
    }
}

tasks.compileJava { dependsOn(tasks.spotlessApply) }
{{coverageGate}}
