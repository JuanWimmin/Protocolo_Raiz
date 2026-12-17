// Código del build de la app: hoy, solo com.raiz.build.ReleaseVersion, la versión que sale del tag
// (plan del SOW 2, 9.2). Java sin dependencias: compila sin bajar nada. Su test JVM está en los tests
// de :app (ver app/build.gradle.kts).
plugins {
    java
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

// Bloqueo de dependencias, como el resto del build (android/build.gradle.kts): sin dependencias, su
// lockfile solo dice qué configuraciones están vacías, y una dependencia nueva aquí también se bloquea.
dependencyLocking {
    lockAllConfigurations()
    lockMode.set(LockMode.STRICT)
}
