// Top-level build file — solo declara los plugins, los aplica cada módulo.
//
// Bloqueo de dependencias (plan del SOW 2: D-36 y 9.2). Todas las configuraciones de cada proyecto
// (dependencyLocking aquí, en app/ y en buildSrc/) y el classpath de cada script (bloque buildscript)
// resuelven exactamente lo que dicen los lockfiles versionados: buildscript-gradle.lockfile y
// settings-gradle.lockfile (el catálogo de versiones) en android/, gradle.lockfile y
// buildscript-gradle.lockfile en android/app/, y gradle.lockfile en android/buildSrc/. En modo estricto,
// un build que resuelva otra versión, un módulo que no está en el lockfile o una configuración sin estado
// bloqueado falla.
//
// Quien añada, quite o suba una dependencia o un plugin regenera todos los lockfiles, desde android/:
//
//   ./gradlew dependencies :app:dependencies :buildSrc:dependencies --write-locks --no-configuration-cache
//
// y los versiona en el mismo commit que el cambio. `dependencies` resuelve todas las configuraciones de
// su proyecto (para Android es la vía que da la documentación de Gradle), y el classpath de los scripts se
// resuelve al configurar.
buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.cyclonedx) apply false
}

dependencyLocking {
    lockAllConfigurations()
    lockMode.set(LockMode.STRICT)
}
