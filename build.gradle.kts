plugins {
    java
}

group = "com.gpsnavigation"
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://maven.enginehub.org/repo/")
}

// WorldGuard (необязательный): флаг регионов «gps-signal». Только compileOnly — на сервере свой.
val worldGuard = "com.sk89q.worldguard:worldguard-bukkit:7.0.9"

// Обычная сборка использует настоящий Paper API (Purpur 1.21.11 полностью с ним совместим).
// Для офлайн-проверки компиляции можно передать -PlocalApiJar=путь/к/api.jar
val localApiJar = providers.gradleProperty("localApiJar").orNull

// DisplayLib не публикуется в Maven. Если его jar лежит в libs/ — компилируемся с ним,
// иначе с заглушкой API из подпроекта displaylib-api-stub (так проект собирается из чистого клона).
val displayLibJars = fileTree("libs") { include("*.jar") }
val useDisplayLibJar = !displayLibJars.isEmpty

val paper26 = configurations.create("paper26") {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
    }
}

// Полный runtime-classpath API 26.3 (с Adventure, Guava и т. д.) — для сверки байткода.
val paper26Runtime = configurations.create("paper26Runtime") {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
    }
}

dependencies {
    val displayLibApi: Any = if (useDisplayLibJar) displayLibJars else project(":displaylib-api-stub")
    compileOnly(displayLibApi)
    compileOnly(worldGuard)
    if (localApiJar != null) {
        compileOnly(files(localApiJar))
    } else {
        compileOnly("io.papermc.paper:paper-api:${providers.gradleProperty("paperApiVersion").get()}")
    }

    // Тесты чистой логики (A*, снимок графа): Bukkit-классы нужны только для загрузки моделей.
    testImplementation("io.papermc.paper:paper-api:${providers.gradleProperty("paperApiVersion").get()}")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    val v26 = providers.gradleProperty("paperApi26Version").get()
    add(paper26.name, "io.papermc.paper:paper-api:$v26")
    add(paper26.name, displayLibApi)
    add(paper26.name, worldGuard)
    add(paper26Runtime.name, "io.papermc.paper:paper-api:$v26")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.compileJava {
    options.release.set(21)
}

tasks.test {
    useJUnitPlatform()
}

tasks.processResources {
    filteringCharset = "UTF-8"
    val props = mapOf("version" to project.version, "apiVersion" to "1.21")
    inputs.properties(props)
    filesMatching("plugin.yml") { expand(props) }
}

tasks.jar {
    archiveFileName.set("GPSNavigation-${project.version}.jar")
    // Плагин обращается к классам сервера по mojang-именам. На 1.21.x атрибут говорит Paper не переименовывать
    // строки рефлексии; на 26.x сервер и так без обфускации, атрибут ни на что не влияет.
    manifest {
        attributes("paperweight-mappings-namespace" to "mojang")
    }
}

// ---------- Совместимость с Paper 26.3 ----------
// Один и тот же jar (Java 21, API 1.21.11) должен работать и на 26.3. Две проверки входят в `check`/`build`:
//  1) compileJava26 — исходники компилируются против paper-api 26.3 (удалённое и изменённое API — ошибка компиляции);
//  2) checkApi26 — готовые классы основной сборки сверяются с API 26.3 на уровне байткода: каждый вызов,
//     поле и класс Bukkit/Paper/Adventure должен существовать с той же сигнатурой (иначе NoSuchMethodError на сервере).

val java25 = javaToolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(25)) }
val java25Launcher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }

val compileJava26 = tasks.register<JavaCompile>("compileJava26") {
    description = "Компилирует исходники плагина против paper-api 26.3 (проверка совместимости)."
    group = "verification"
    javaCompiler.set(java25)
    source = sourceSets.main.get().java
    classpath = paper26
    destinationDirectory.set(layout.buildDirectory.dir("classes/java26"))
    options.release.set(25)
}

// Проверяльщик байткода — отдельный набор исходников на Java 25 (java.lang.classfile).
val apiCheck = sourceSets.create("apiCheck") {
    java.srcDir("gradle/api-check")
}

tasks.named<JavaCompile>(apiCheck.compileJavaTaskName) {
    javaCompiler.set(java25)
    options.release.set(25)
}

val checkApi26 = tasks.register<JavaExec>("checkApi26") {
    description = "Сверяет байткод плагина с paper-api 26.3: все обращения к API должны существовать."
    group = "verification"
    dependsOn(tasks.compileJava)
    javaLauncher.set(java25Launcher)
    classpath = apiCheck.output
    mainClass.set("ApiCheck")
    // Вывод на русском: без явной кодировки консоль Windows показывает кракозябры.
    jvmArgs("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    val classes = sourceSets.main.get().output.classesDirs
    inputs.files(classes)
    inputs.files(paper26Runtime)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(classes.asPath, paper26Runtime.asPath)
    })
}

tasks.check {
    dependsOn(compileJava26, checkApi26)
}

// ---------- Отдельный jar для 26.3 ----------
// Те же исходники, скомпилированные compileJava26 (Java 25, paper-api 26.3), и plugin.yml с api-version 26.3.
// Запускается только на серверах 26.x (Java 25); для 1.21.11 — обычный jar.

val processResources26 = tasks.register<ProcessResources>("processResources26") {
    from(sourceSets.main.get().resources)
    into(layout.buildDirectory.dir("resources/java26"))
    filteringCharset = "UTF-8"
    val props = mapOf("version" to project.version, "apiVersion" to "26.3")
    inputs.properties(props)
    filesMatching("plugin.yml") { expand(props) }
}

val jar26 = tasks.register<Jar>("jar26") {
    description = "Собирает GPSNavigation-<версия>-26.3.jar (Java 25, API 26.3)."
    group = "build"
    from(compileJava26) {
        // Служебный файл инкрементальной компиляции Gradle лежит рядом с классами — в jar он не нужен.
        exclude("previous-compilation-data.bin")
    }
    from(processResources26)
    archiveFileName.set("GPSNavigation-${project.version}-26.3.jar")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    manifest {
        attributes("paperweight-mappings-namespace" to "mojang")
    }
}

tasks.assemble {
    dependsOn(jar26)
}
