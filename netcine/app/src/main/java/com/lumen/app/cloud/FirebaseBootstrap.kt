package com.lumen.app.cloud

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Bootstrap preguiçoso e opcional do Firebase.
 *
 * Sem `app/google-services.json` (que fica fora do Git e só aplica o plugin Google
 * Services quando existe), [FirebaseApp.initializeApp] devolve null e [cloud] devolve
 * null. O app continua 100% local/offline nesse cenário.
 */
data class FirebaseCloud(
    val auth: CloudAuthRepository,
    val gateway: CloudGateway,
)

object FirebaseBootstrap {

    /** Inicializa o Firebase sob demanda; nunca lança. Retorna null se não houver config. */
    fun cloud(context: Context): FirebaseCloud? {
        return try {
            val app = FirebaseApp.initializeApp(context.applicationContext) ?: return null
            // Confirma que Auth e Firestore estão utilizáveis neste aparelho.
            FirebaseAuth.getInstance(app)
            val firestore = FirebaseFirestore.getInstance(app)
            FirebaseCloud(
                auth = FirebaseAuthRepository(app),
                gateway = FirebaseCloudGateway(app, firestore),
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun isAvailable(context: Context): Boolean = cloud(context) != null

    /** Usado pelos testes/emulador com um [FirebaseApp] já configurado programaticamente. */
    fun cloudFor(
        app: FirebaseApp,
        firestore: FirebaseFirestore = FirebaseFirestore.getInstance(app),
    ): FirebaseCloud = FirebaseCloud(
        auth = FirebaseAuthRepository(app),
        gateway = FirebaseCloudGateway(app, firestore),
    )
}
