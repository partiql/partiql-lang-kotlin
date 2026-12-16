/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

plugins {
    id(Plugins.antlr)
    id(Plugins.conventions)
    id(Plugins.publish)
    id(Plugins.testFixtures)
}

dependencies {
    // ANTLR generates the SQL/JSON path parser (src/main/antlr/JsonPath.g4). Its runtime is shaded into the jar under
    // org.partiql.spi.thirdparty.antlr, as partiql-parser does, so it never conflicts with a host's ANTLR.
    antlr(Deps.antlr)
    shadow(Deps.antlrRuntime)
    api(Deps.ionElement)
    implementation(Deps.kotlinxCollections)
    implementation(Deps.jacksonCore)
    testImplementation(Deps.kasechange)
    testImplementation(Deps.snapshotTest)
    testImplementation(Deps.slf4j)
}

// partiql-parser shades its own copy of ANTLR under org.partiql.parser.thirdparty.antlr, so an application that uses
// both ships two. Reusing one copy is https://github.com/partiql/partiql-lang-kotlin/issues/2045.
val relocations = mapOf(
    "org.antlr" to "org.partiql.spi.thirdparty.antlr"
)

tasks.shadowJar {
    dependsOn(tasks.named("generateGrammarSource"))
    configurations = listOf(project.configurations.shadow.get())
    for ((from, to) in relocations) {
        relocate(from, to)
    }
}

// Workaround for https://github.com/johnrengelman/shadow/issues/651
components.withType(AdhocComponentWithVariants::class.java).forEach { c ->
    c.withVariantsFromConfiguration(project.configurations.shadowRuntimeElements.get()) {
        skip()
    }
}

tasks.generateGrammarSource {
    val antlrPackage = "org.partiql.spi.internal.value.json.path.antlr"
    val antlrSources = "${layout.buildDirectory.get()}/generated-src/${antlrPackage.replace('.', '/')}"
    maxHeapSize = "64m"
    arguments = listOf("-visitor", "-long-messages", "-package", antlrPackage)
    outputDirectory = File(antlrSources)
}

apiValidation {
    ignoredPackages.addAll(
        listOf(
            "org.partiql.spi.internal.value.json.path.antlr"
        )
    )
}

// Each source set (main, test, testFixtures) has its own ANTLR task; only main has a grammar.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(tasks.withType<AntlrTask>())
}

tasks.withType<org.jetbrains.dokka.gradle.DokkaTask>().configureEach {
    dependsOn(tasks.withType<AntlrTask>())
}

tasks.withType<org.jlleitschuh.gradle.ktlint.tasks.BaseKtLintCheckTask>().configureEach {
    dependsOn(tasks.withType<AntlrTask>())
}

// TODO: Once we move to only public Java APIs, we can use Javadoc.
// Need to add this as we have both Java and Kotlin sources. Dokka already handles multi-language projects. If
// Javadoc is enabled, we end up overwriting index.html (causing compilation errors).
tasks.withType<Javadoc> {
    enabled = false
}

tasks.withType<Jar>().configureEach {
    // ensure "generateGrammarSource" is called before "sourcesJar".
    dependsOn(tasks.withType<AntlrTask>())
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.compileTestFixturesKotlin {
    kotlinOptions.jvmTarget = Versions.jvmTarget
    kotlinOptions.apiVersion = Versions.kotlinApi
    kotlinOptions.languageVersion = Versions.kotlinLanguage
}

publish {
    artifactId = "partiql-spi"
    name = "PartiQL SPI"
    description = "Pluggable interfaces to allow for custom logic within the PartiQL library."
    // The ANTLR Gradle plugin adds the full "antlr4" tool to the API configuration
    // (https://github.com/gradle/gradle/issues/820). The shaded jar holds the runtime it needs, so the POM leaves it out.
    excludedDependencies = setOf("antlr4")
}
