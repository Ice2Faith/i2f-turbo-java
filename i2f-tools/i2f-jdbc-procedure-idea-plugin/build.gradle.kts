plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "1.9.22"
    id("org.jetbrains.intellij") version "1.17.2"
}

group = "i2f.turbo"
version = "1.0"

repositories {
//    mavenCentral()
    // TODO 切换中央仓库
    maven{
        url = uri("https://maven.aliyun.com/repository/public")
    }

    // 新增 flatDir，指定本地 JAR 包所在的目录
    flatDir {
        dirs("lib")
    }
}

dependencies {
    implementation("org.antlr:antlr4-runtime:4.13.2")
    implementation("org.apache.velocity:velocity-engine-core:2.3") {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    // 核心依赖
    implementation("com.fasterxml.jackson.core:jackson-databind:2.13.5")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.13.5")
    // 本地依赖
//    implementation(fileTree(mapOf("dir" to "lib", "include" to listOf("*.jar"))))
    implementation(":i2f-extension-xproc4j:1.0-jdk8")
    // xproc4j 语法验证依赖
    implementation("ognl:ognl:3.4.11")
    implementation("org.apache.groovy:groovy:4.0.18")
    implementation("org.openjdk.nashorn:nashorn-core:15.4")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters"))
}

// Configure Gradle IntelliJ Plugin
// Read more: https://plugins.jetbrains.com/docs/intellij/tools-gradle-intellij-plugin.html
intellij {
//    version.set("2023.2.5")
//    type.set("IC") // Target IDE Platform
     // TODO 不使用下载，直接使用本地安装目录
//    localPath.set("C:\\Program Files\\JetBrains\\IntelliJ IDEA 2024.1")
    localPath.set("D:\\Program Files\\JetBrains\\IntelliJ IDEA 2024.2.1")

    plugins.set(listOf(
        /* Plugin Dependencies */
        "com.intellij.java",
        // database 属于 Ultimate 订阅功能，这里仅作为编译期依赖；运行时在 plugin.xml 中是可选依赖
        "com.intellij.database",
        // velocity（VTL）同样属于 Ultimate 订阅功能，仅作为编译期依赖；运行时在 plugin.xml 中是可选依赖
        "com.intellij.velocity",
        "org.intellij.intelliLang",
        // .properties 语言支持（免费捆绑插件），此前依赖 velocity 传递引入，避免隐式依赖
        "com.intellij.properties",
//        "com.intellij.modules.xml",
        "org.jetbrains.plugins.yaml",
    )
    )

}

tasks {
    // Set the JVM compatibility versions
    withType<JavaCompile> {
        sourceCompatibility = "17"
        targetCompatibility = "17"
    }
    withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
        kotlinOptions.jvmTarget = "17"
    }

    patchPluginXml {
        sinceBuild.set("232")
        untilBuild.set("263.*")
    }

    signPlugin {
        certificateChain.set(System.getenv("CERTIFICATE_CHAIN"))
        privateKey.set(System.getenv("PRIVATE_KEY"))
        password.set(System.getenv("PRIVATE_KEY_PASSWORD"))
    }

    publishPlugin {
        token.set(System.getenv("PUBLISH_TOKEN"))
    }
}
