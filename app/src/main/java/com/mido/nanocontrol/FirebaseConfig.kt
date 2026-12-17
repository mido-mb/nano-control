package com.mido.nanocontrol

/**
 * الإعداد الوحيد اللي يحتاجو التطبيق.
 *
 * عمّر القيمتين من Firebase Console (شوف README):
 *  - PROJECT_ID: معرف المشروع، مثلاً "nano-control-12345"
 *  - API_KEY: مفتاح الويب من إعدادات المشروع. هذا المفتاح ماشي سر،
 *    الحماية الحقيقية هي قواعد Firestore وكود الربط الطويل.
 *
 * التطبيق يخدم بـFirestore REST، على ذيك ما يحتاجش google-services.json
 * ولا تبعيات Firebase.
 */
object FirebaseConfig {
    const val PROJECT_ID = "nano-control"
    const val API_KEY = "AIzaSyC5pS0EwLx1wfxB9uC5F9uQ1uO6jH3oN8s"

    val isConfigured: Boolean get() = PROJECT_ID.isNotBlank() && API_KEY.isNotBlank()
}
