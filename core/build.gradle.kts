plugins { `java-library` }
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
dependencies {
    implementation("com.google.code.gson:gson:2.11.0") { exclude(group = "com.google.errorprone") }
    testImplementation("junit:junit:4.13.2")
}
