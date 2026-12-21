plugins {
	kotlin("jvm") version "2.4.21"
	kotlin("plugin.spring") version "2.4.21"
	id("org.springframework.boot") version "4.2.0"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "com.ledger"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
}

// MockWebServer3(테스트)는 OkHttp 5 필요 → Boot 관리 버전(4.x) 덮어쓰기
extra["okhttp.version"] = "5.5.1"

// 스프링 클라우드 의존성 버전 관리 BOM (2026.0.x = Spring Boot 4.2 대응)
dependencyManagement {
	imports {
		mavenBom("org.springframework.cloud:spring-cloud-dependencies:2026.0.0")
	}
}

dependencies {
	// Spring Cloud Gateway (WebFlux + Netty 기반, 논블로킹)
	// 주의: spring-boot-starter-webmvc(Tomcat)와 함께 추가하면 안 된다.
	implementation("org.springframework.cloud:spring-cloud-starter-gateway-server-webflux")
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	// Swagger UI: backend·ledger-api 의 OpenAPI 문서를 게이트웨이에서 함께 보여 준다
	implementation("org.springdoc:springdoc-openapi-starter-webflux-ui:3.2.1")
	implementation("org.jetbrains.kotlin:kotlin-reflect")
	implementation("org.jetbrains.kotlin:kotlin-stdlib")

	testImplementation("org.springframework.boot:spring-boot-starter-webflux-test")
	testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
	compilerOptions {
		freeCompilerArgs.addAll("-Xjsr305=strict", "-Xemit-jvm-type-annotations")
	}
}

tasks.withType<Test> {
	useJUnitPlatform()
}
