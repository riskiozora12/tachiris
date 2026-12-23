package mihon.gradle.configurations

import com.gradleup.tapmoc.configureJavaCompatibility
import mihon.gradle.extensions.mihonx
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.HasConfigurableKotlinCompilerOptions
import org.jetbrains.kotlin.gradle.dsl.KotlinBaseExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompileCommon

fun Project.configureKotlin() {
    configureJavaCompatibility(mihonx.versions.java.get().toInt())
    // Mihon sets returnValueCheckerMode=Full here; SY's Kotlin 2.4.21 gradle
    // plugin has no such API yet, so pass the compiler flag directly.
    tasks.withType<KotlinCompileCommon>().configureEach {
        compilerOptions.freeCompilerArgs.add("-Xreturn-value-checker=full")
    }
    extensions.configure<KotlinBaseExtension> {
        if (this is HasConfigurableKotlinCompilerOptions<*>) {
            compilerOptions {
                freeCompilerArgs.add("-Xreturn-value-checker=full")
            }
        }
    }
}
