import java.net.InetAddress
import java.net.URI
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val remoteTest = providers.gradleProperty("devsync.remoteTest").orNull == "true"
val laptopApiUrl = providers.gradleProperty("devsync.laptopApiBaseUrl").orNull
val laptopCaFile = providers.gradleProperty("devsync.laptopCaFile").orNull
val studioSettings =
    Properties().apply {
        if (!remoteTest && !providers.gradleProperty("devsync.apiBaseUrl").isPresent) {
            providers
                .fileContents(rootProject.layout.projectDirectory.file("devsync.local.properties"))
                .asText
                .orNull
                ?.reader()
                ?.use { load(it) }
        }
    }
val studioApiUrl = studioSettings.getProperty("apiBaseUrl")
val studioCaFile = studioSettings.getProperty("caFile")

require((laptopApiUrl == null) == (laptopCaFile == null)) {
    "Set both devsync.laptopApiBaseUrl and devsync.laptopCaFile to assemble the laptop APK"
}

require((studioApiUrl == null) == (studioCaFile == null)) {
    "devsync.local.properties must contain both apiBaseUrl and caFile"
}

fun laptopHost(url: String): String {
    val uri = URI(url)
    val host = uri.host.orEmpty()
    val address =
        if (host.matches(Regex("""(?:[0-9]{1,3}\.){3}[0-9]{1,3}"""))) {
            InetAddress.getByName(host)
        } else {
            null
        }
    require(
        address != null &&
            address.isSiteLocalAddress &&
            address.hostAddress == host &&
            uri.scheme == "https" &&
            uri.rawPath == "/" &&
            (uri.port == -1 || uri.port in 1..65535) &&
            uri.userInfo == null &&
            uri.rawQuery == null &&
            uri.rawFragment == null
    ) {
        "The laptop API URL must use HTTPS, a private IPv4 address, and a trailing /"
    }
    return host
}

val laptopApiHost = laptopApiUrl?.let(::laptopHost)
val studioApiHost = studioApiUrl?.let(::laptopHost)

abstract class GenerateLaptopNetworkSecurity : DefaultTask() {
    @get:Input abstract val laptopHost: Property<String>

    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val caFile: RegularFileProperty

    @get:OutputDirectory abstract val resourceDirectory: DirectoryProperty

    @TaskAction
    fun writeResources() {
        val certificates =
            caFile.get().asFile.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificates(it)
            }
        val certificate = certificates.singleOrNull() as? X509Certificate
        require(certificate != null && certificate.basicConstraints >= 0) {
            "devsync.laptopCaFile must contain one public X.509 CA certificate"
        }

        val resources = resourceDirectory.get().asFile
        val caResource = resources.resolve("raw/laptop_ca.der")
        caResource.parentFile.mkdirs()
        caResource.writeBytes(certificate.encoded)
        val networkConfig = resources.resolve("xml/laptop_network_security.xml")
        networkConfig.parentFile.mkdirs()
        networkConfig.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <network-security-config>
                <base-config cleartextTrafficPermitted="false" />
                <domain-config cleartextTrafficPermitted="false">
                    <domain includeSubdomains="false">${laptopHost.get()}</domain>
                    <trust-anchors>
                        <certificates src="@raw/laptop_ca" />
                    </trust-anchors>
                </domain-config>
            </network-security-config>
            """
                .trimIndent()
        )
    }
}

fun isRemoteHost(host: String): Boolean {
    val name = host.trimEnd('.').lowercase(Locale.ROOT)
    val literal = name.removePrefix("[").removeSuffix("]")
    if (':' in literal || literal.all { it.isDigit() || it == '.' }) {
        val address = runCatching { InetAddress.getByName(literal) }.getOrNull() ?: return false
        val first = address.address[0].toInt() and 0xff
        val second = address.address[1].toInt() and 0xff
        val privateRange =
            if (address.address.size == 4) first == 0 || (first == 100 && second in 64..127)
            else first and 0xfe == 0xfc
        return !privateRange &&
            !address.isAnyLocalAddress &&
            !address.isLoopbackAddress &&
            !address.isLinkLocalAddress &&
            !address.isSiteLocalAddress &&
            !address.isMulticastAddress
    }
    return '.' in name &&
        listOf(
                ".localhost",
                ".local",
                ".localdomain",
                ".lan",
                ".internal",
                ".test",
                ".invalid",
                ".home.arpa",
            )
            .none { name.endsWith(it) }
}

android {
    namespace = "ru.senyapunk.devsyncmessenger"
    compileSdk { version = release(36) }

    defaultConfig {
        applicationId = "ru.senyapunk.devsyncmessenger"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        val configuredApiUrl = providers.gradleProperty("devsync.apiBaseUrl").orNull
        if (configuredApiUrl != null) {
            val uri = URI(configuredApiUrl)
            val host = uri.host
            require(
                uri.scheme.equals("https", ignoreCase = true) &&
                    host != null &&
                    isRemoteHost(host) &&
                    (uri.port == -1 || uri.port in 1..65535) &&
                    uri.userInfo == null &&
                    uri.query == null &&
                    uri.fragment == null &&
                    configuredApiUrl.endsWith('/')
            ) {
                "devsync.apiBaseUrl must be a remote HTTPS URL ending in /, without credentials or query parameters"
            }
        }
        val apiUrl = configuredApiUrl ?: "https://devsync.invalid/"
        buildConfigField(
            "String",
            "API_BASE_URL",
            "\"${apiUrl.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testBuildType = "fixture"
    buildTypes {
        debug {
            if (remoteTest) {
                applicationIdSuffix = ".remote"
                manifestPlaceholders["devsyncDebugLabel"] = "DevSync Test"
            } else {
                manifestPlaceholders["devsyncDebugLabel"] = "@string/app_name"
            }
        }
        create("fixture") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".fixture"
            matchingFallbacks += "debug"
        }
        if (laptopApiUrl != null) {
            create("laptop") {
                initWith(getByName("debug"))
                applicationIdSuffix = ".laptop"
                matchingFallbacks += "debug"
                buildConfigField("String", "API_BASE_URL", "\"$laptopApiUrl\"")
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // Build types that use initWith(debug) keep their own endpoint and certificate policy.
        getByName("debug").apply {
            manifestPlaceholders["devsyncDebugNetworkSecurityConfig"] =
                if (studioApiHost == null) "@null" else "@xml/laptop_network_security"
            if (studioApiUrl != null) {
                buildConfigField("String", "API_BASE_URL", "\"$studioApiUrl\"")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

androidComponents {
    listOf(
            Triple("laptop", laptopApiHost, laptopCaFile),
            Triple("debug", studioApiHost, studioCaFile),
        )
        .forEach { (buildType, host, certificatePath) ->
            if (host == null || certificatePath == null) return@forEach
            onVariants(selector().withBuildType(buildType)) { variant ->
                val taskName =
                    "generate${variant.name.replaceFirstChar(Char::uppercaseChar)}NetworkSecurity"
                val networkSecurityTask =
                    tasks.register<GenerateLaptopNetworkSecurity>(taskName) {
                        laptopHost.set(host)
                        caFile.set(layout.projectDirectory.file(certificatePath))
                    }
                variant.sources.res?.addGeneratedSourceDirectory(
                    networkSecurityTask,
                    GenerateLaptopNetworkSecurity::resourceDirectory,
                )
            }
        }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    add("fixtureImplementation", libs.androidx.compose.ui.test.manifest)

    implementation(libs.retrofit)
    implementation(libs.retrofit.gson)
    implementation(libs.okhttp)
}
