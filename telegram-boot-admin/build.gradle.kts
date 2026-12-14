plugins {
    `java-library`
    alias(libs.plugins.kotlin.compose)
}

dependencies {
    implementation(libs.compose.html)
    implementation(libs.compose.runtime)
    implementation(libs.compose.browser.subset)
    implementation(project(":telegram-boot-telegram"))
    implementation(libs.bundles.telegram)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("tools.jackson.module:jackson-module-kotlin")
    runtimeOnly("com.h2database:h2")
}
