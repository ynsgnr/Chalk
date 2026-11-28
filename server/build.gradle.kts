plugins { kotlin("jvm") }
kotlin { jvmToolchain(17) }

val ktor = "3.1.3"
dependencies {
    api(project(":core"))
    implementation("io.ktor:ktor-server-core:$ktor")
    implementation("io.ktor:ktor-server-cio:$ktor")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    testRuntimeOnly("org.slf4j:slf4j-simple:2.0.17")
    testImplementation(kotlin("test"))
}

// PC demo: fake camera + fake scanner on CHALK_PORT (default 8080). Fakes live in src/test.
tasks.register<JavaExec>("demo") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "chalk.server.DemoKt"
}
