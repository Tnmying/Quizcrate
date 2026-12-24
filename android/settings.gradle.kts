import org.gradle.api.initialization.resolve.RepositoriesMode

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository {
                ivy {
                    name = "PaddleOCR"
                    url = uri("https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/")
                    patternLayout { artifact("[module].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeGroup("paddleocr.models") }
        }
    }
}

rootProject.name = "OfflineQuiz"
include(":app")
