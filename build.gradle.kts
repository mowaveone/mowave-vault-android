import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("com.android.library") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.4.21"
    `maven-publish`
    signing
}

group = "com.mowaveone"
version = "0.2.0"

android {
    namespace = "com.mowave.vault"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main").java.srcDirs("src/main/kotlin")
        getByName("test").java.srcDirs("src/test/kotlin")
    }

    testOptions {
        unitTests.all {
            // Os testes leem os vetores compartilhados: a pasta vault-vectors do espelho público ou a do monorepo.
            val here = file("vault-vectors")
            it.systemProperty("mowave.vectors.dir", (if (here.exists()) here else file("../vault-vectors")).absolutePath)
        }
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // SDK publicado: o compilador novo não sobe o piso de quem usa. Linguagem e API na 2.1, que
        // projetos com Kotlin 2.0 em diante leem.
        languageVersion.set(KotlinVersion.KOTLIN_2_1)
        apiVersion.set(KotlinVersion.KOTLIN_2_1)
    }
}

dependencies {
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    testImplementation("junit:junit:4.13.2")
}

// Coordenadas e metadados do Maven Central. Sem chave GPG no ambiente nada é assinado; o envio é
// manual: `./gradlew centralBundle` gera o zip em build/ para o Central Portal (central.sonatype.com).
// O endereço do repositório público vai em -Pmowave.scmUrl=... ou em gradle.properties do usuário.
val scmUrl = providers.gradleProperty("mowave.scmUrl")

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = "com.mowaveone"
            artifactId = "vault-android"
            version = project.version.toString()
            afterEvaluate { from(components["release"]) }
            pom {
                name.set("MoWave Vault for Android")
                description.set("Android SDK for MoWave Vault. Encrypts the card on the device and signs purchase approvals with a key kept in the Android Keystore.")
                url.set("https://docs.mowaveone.com")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
                developers {
                    developer {
                        id.set("mowave")
                        name.set("MOWAVE TECNOLOGIA LTDA")
                        url.set("https://mowaveone.com")
                    }
                }
                if (scmUrl.isPresent) {
                    scm {
                        url.set(scmUrl.get())
                        connection.set("scm:git:${scmUrl.get()}.git")
                        developerConnection.set("scm:git:${scmUrl.get()}.git")
                    }
                }
            }
        }
    }
    repositories {
        maven {
            name = "centralBundle"
            url = uri(layout.buildDirectory.dir("central-bundle"))
        }
    }
}

signing {
    // Assina com o gpg local (a senha vem do gpg-agent): -Psigning.gnupg.keyName=<id da chave>.
    // Em CI, a chave ASCII-armored e a senha vêm de MOWAVE_GPG_KEY e MOWAVE_GPG_PASSPHRASE.
    val key = providers.environmentVariable("MOWAVE_GPG_KEY")
    val pass = providers.environmentVariable("MOWAVE_GPG_PASSPHRASE")
    if (key.isPresent) {
        useInMemoryPgpKeys(key.get(), pass.orNull)
        sign(publishing.publications["release"])
    } else if (providers.gradleProperty("signing.gnupg.keyName").isPresent) {
        useGpgCmd()
        sign(publishing.publications["release"])
    }
}

// Cada pacote sai só com a versão atual: sem isso a pasta guarda versões antigas e o Central recusa o zip inteiro.
tasks.matching { it.name == "publishReleasePublicationToCentralBundleRepository" }.configureEach {
    doFirst { delete(layout.buildDirectory.dir("central-bundle")) }
}

tasks.register<Zip>("centralBundle") {
    group = "publishing"
    description = "Zip no formato do Central Portal, com POM, AAR, fontes, javadoc, assinaturas e somas."
    dependsOn("publishReleasePublicationToCentralBundleRepository")
    doFirst {
        check(scmUrl.isPresent) { "Informe o repositório público com -Pmowave.scmUrl=https://github.com/..." }
        check(providers.environmentVariable("MOWAVE_GPG_KEY").isPresent || providers.gradleProperty("signing.gnupg.keyName").isPresent) { "Informe -Psigning.gnupg.keyName=<id da chave> (gpg local) ou defina MOWAVE_GPG_KEY e MOWAVE_GPG_PASSPHRASE" }
    }
    from(layout.buildDirectory.dir("central-bundle"))
    archiveFileName.set("vault-android-${project.version}-bundle.zip")
    destinationDirectory.set(layout.buildDirectory)
}
