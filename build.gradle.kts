plugins {
    java
    id("com.android.application") version "8.13.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
}

// build/libs/RootFiles.jar: starts the app on a phone from this computer (see launcher/Launch.java)
sourceSets.main { java.setSrcDirs(listOf("launcher")) }
tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
tasks.jar {
    manifest { attributes["Main-Class"] = "Launch" }
    dependsOn(":mobile:assembleDebug")
}
