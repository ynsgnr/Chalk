plugins { kotlin("jvm") }
kotlin { jvmToolchain(17) }
dependencies {
    // Android supplies org.opencv:opencv:4.14.0; the PC supplies org.openpnp:opencv (same Java API). Consumers add one.
    compileOnly("org.openpnp:opencv:4.9.0-0")
    testImplementation("org.openpnp:opencv:4.9.0-0")
    testImplementation(kotlin("test"))
}
tasks.test { useJUnitPlatform() }
