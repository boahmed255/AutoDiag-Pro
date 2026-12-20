package com.autodiag.pro

/**
 * Compact bilingual generic OBD-II DTC reference.
 * Descriptions and causes are guidance only; confirm against OEM service data.
 */
object DtcDecoder {
    private data class Entry(
        val ar: String,
        val en: String,
        val causes: String
    )

    private val entries = mapOf(
        "P0100" to Entry("عطل دائرة حساس تدفق الهواء MAF", "Mass or Volume Air Flow Circuit Malfunction", "الحساس أو الأسلاك أو الفيشة أو تسريب هواء بعد الحساس."),
        "P0101" to Entry("قراءة حساس الهواء خارج النطاق المتوقع", "Mass Air Flow Range/Performance", "اتساخ MAF أو تهريب هواء أو انسداد فلتر الهواء أو مشكلة أسلاك."),
        "P0102" to Entry("إشارة حساس الهواء منخفضة", "Mass Air Flow Circuit Low Input", "حساس MAF أو تغذيته الكهربائية أو قطع/قصر في الأسلاك."),
        "P0103" to Entry("إشارة حساس الهواء مرتفعة", "Mass Air Flow Circuit High Input", "دائرة الحساس أو توصيل كهربائي غير سليم."),
        "P0110" to Entry("عطل دائرة حرارة هواء السحب", "Intake Air Temperature Circuit Malfunction", "حساس IAT أو الفيشة أو الأسلاك."),
        "P0115" to Entry("عطل دائرة حرارة سائل تبريد المحرك", "Engine Coolant Temperature Circuit", "حساس ECT أو الأسلاك أو مستوى سائل التبريد."),
        "P0117" to Entry("إشارة حرارة المحرك منخفضة كهربائياً", "Engine Coolant Temperature Circuit Low", "قصر بالدائرة أو حساس ECT تالف."),
        "P0118" to Entry("إشارة حرارة المحرك مرتفعة كهربائياً", "Engine Coolant Temperature Circuit High", "قطع بالدائرة أو فيشة مفصولة أو حساس ECT."),
        "P0128" to Entry("حرارة المحرك أقل من حرارة التشغيل المتوقعة", "Coolant Thermostat Below Regulating Temperature", "ثرموستات عالق مفتوحاً أو حساس حرارة أو مستوى تبريد منخفض."),
        "P0121" to Entry("خلل أداء حساس موضع الخانق", "Throttle/Pedal Position Sensor Range/Performance", "حساس الخانق أو اتساخ بوابة الهواء أو الأسلاك."),
        "P0130" to Entry("عطل دائرة حساس الأكسجين Bank 1 Sensor 1", "O2 Sensor Circuit Malfunction", "حساس الأكسجين أو التسخين أو الأسلاك أو تهريب العادم."),
        "P0135" to Entry("عطل سخان حساس الأكسجين", "O2 Sensor Heater Circuit Malfunction", "سخان الحساس أو الفيوز أو التوصيلات."),
        "P0171" to Entry("خليط الوقود فقير — Bank 1", "System Too Lean Bank 1", "تهريب هواء أو MAF متسخ أو ضغط وقود منخفض أو تهريب فاكيوم."),
        "P0172" to Entry("خليط الوقود غني — Bank 1", "System Too Rich Bank 1", "بخاخ يسرّب أو ضغط وقود مرتفع أو MAF أو حساس أكسجين."),
        "P0174" to Entry("خليط الوقود فقير — Bank 2", "System Too Lean Bank 2", "تهريب هواء أو ضعف ضغط الوقود أو قراءة MAF غير صحيحة."),
        "P0201" to Entry("عطل دائرة بخاخ الأسطوانة الأولى", "Injector Circuit/Open Cylinder 1", "بخاخ أو فيشة أو أسلاك أو مشغل كمبيوتر المحرك."),
        "P0300" to Entry("اختلال احتراق عشوائي أو متعدد الأسطوانات", "Random/Multiple Cylinder Misfire Detected", "بواجي أو كويلات أو بخاخات أو ضغط وقود أو تسريب هواء أو ضعف ضغط الأسطوانات."),
        "P0301" to Entry("اختلال احتراق الأسطوانة الأولى", "Cylinder 1 Misfire Detected", "بوجي أو كويل أو بخاخ أو ضغط ميكانيكي للأسطوانة الأولى."),
        "P0302" to Entry("اختلال احتراق الأسطوانة الثانية", "Cylinder 2 Misfire Detected", "بوجي أو كويل أو بخاخ أو ضغط ميكانيكي للأسطوانة الثانية."),
        "P0303" to Entry("اختلال احتراق الأسطوانة الثالثة", "Cylinder 3 Misfire Detected", "بوجي أو كويل أو بخاخ أو ضغط ميكانيكي للأسطوانة الثالثة."),
        "P0304" to Entry("اختلال احتراق الأسطوانة الرابعة", "Cylinder 4 Misfire Detected", "بوجي أو كويل أو بخاخ أو ضغط ميكانيكي للأسطوانة الرابعة."),
        "P0325" to Entry("عطل دائرة حساس الطرق/الصفع", "Knock Sensor 1 Circuit Malfunction", "حساس الطرق أو الأسلاك أو تركيب/شد غير صحيح."),
        "P0420" to Entry("كفاءة المحول الحفاز أقل من الحد — Bank 1", "Catalyst System Efficiency Below Threshold Bank 1", "محول حفاز متدهور أو حساس أكسجين أو تسريب عادم أو اختلال احتراق سابق."),
        "P0430" to Entry("كفاءة المحول الحفاز أقل من الحد — Bank 2", "Catalyst System Efficiency Below Threshold Bank 2", "محول حفاز أو حساس أكسجين أو تهريب عادم."),
        "P0442" to Entry("تسريب صغير في نظام أبخرة الوقود EVAP", "EVAP System Small Leak Detected", "غطاء خزان الوقود أو خرطوم أو صمام تطهير/تهوية."),
        "P0455" to Entry("تسريب كبير في نظام أبخرة الوقود EVAP", "EVAP System Large Leak Detected", "غطاء الخزان أو خرطوم مفصول أو تسريب كبير بالنظام."),
        "P0500" to Entry("عطل إشارة حساس سرعة المركبة", "Vehicle Speed Sensor Malfunction", "حساس السرعة أو الأسلاك أو حلقة ABS؛ تحقق من بيانات الشركة."),
        "P0562" to Entry("جهد النظام الكهربائي منخفض", "System Voltage Low", "بطارية ضعيفة أو دينمو أو سير أو توصيلات وأرضي."),
        "P0563" to Entry("جهد النظام الكهربائي مرتفع", "System Voltage High", "منظم شحن الدينمو أو التوصيلات."),
        "P0606" to Entry("خلل معالج كمبيوتر المحرك", "PCM/ECM Processor Fault", "تغذية أو أرضي الكمبيوتر أو خلل وحدة التحكم؛ يلزم تشخيص متخصص."),
        "P0700" to Entry("كمبيوتر ناقل الحركة أبلغ عن وجود عطل", "Transmission Control System Malfunction", "اقرأ أكواد وحدة القير TCM بأداة تدعم الشركة؛ P0700 ليس وصف العطل التفصيلي."),
        "P0715" to Entry("عطل دائرة حساس سرعة دخل ناقل الحركة", "Input/Turbine Speed Sensor Circuit", "حساس سرعة الإدخال أو الأسلاك أو مشكلة داخل ناقل الحركة.")
    )

    fun describe(code: String, arabic: Boolean): String {
        val entry = entries[code.uppercase()]
        if (entry == null) {
            return if (arabic) {
                "الوصف غير متوفر في قاعدة البيانات الأولية.\\nالأسباب المحتملة: يلزم الرجوع إلى دليل الشركة وبيانات السيارة."
            } else {
                "Description is not available in the built-in reference.\\nPossible causes: consult the vehicle manufacturer's service information."
            }
        }
        return if (arabic) {
            "${entry.ar}\\nالأسباب المحتملة: ${entry.causes}"
        } else {
            "${entry.en}\\nPossible causes: verify the related sensor, wiring and vehicle-specific service information."
        }
    }

    fun describeArabic(code: String): String = describe(code, arabic = true)
}
