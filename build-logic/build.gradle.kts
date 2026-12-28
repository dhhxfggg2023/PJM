plugins {
    `java-gradle-plugin`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

gradlePlugin {
    plugins {
        create("pjmGuards") {
            id = "com.dhhxfggg.pjm.guards"
            implementationClass = "com.dhhxfggg.pjm.buildlogic.PjmGuardsPlugin"
        }
    }
}
