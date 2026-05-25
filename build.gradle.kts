plugins {
    kotlin("jvm") version "2.2.21"
}

group = "org.example"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.apache.commons:commons-math3:3.6.1")
    testImplementation(kotlin("test"))
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
    implementation("com.github.holgerbrandl:kalasim:1.0.6")
    // Kandy — основная библиотека для построения графиков
    implementation("org.jetbrains.kotlinx:kandy-lets-plot:0.8.3")

    // Статистические утилиты для Kandy (опционально)
    //implementation("org.jetbrains.kotlinx:kotlin-statistics-jvm:0.8.3")

    //implementation("org.jetbrains.kandy:lets-plot-kotlin:4.0.0")
    //implementation("org.jetbrains.kandy:lets-plot-kotlin-jvm:4.0.0")
    //implementation("org.jetbrains.lets-plot:lets-plot-image:4.0.0")
}


tasks.test {
    useJUnitPlatform()
}