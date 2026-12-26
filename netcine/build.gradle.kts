plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    // Google Services (Firebase): declarado aqui, mas só aplicado no app quando
    // app/google-services.json existir (o arquivo é local e ignorado pelo Git).
    id("com.google.gms.google-services") version "4.6.0" apply false
}
