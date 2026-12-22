package com.autodiag.pro

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Small offline DTC catalogue. OEM-specific definitions must be added with
 * manufacturer/model/year metadata; generic descriptions are guidance only.
 */
class DtcDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext, "autodiag_dtc.db", null, 2
) {
    data class Entry(
        val code: String,
        val system: String,
        val severity: Int,
        val titleAr: String,
        val titleEn: String,
        val summaryAr: String,
        val causes: String,
        val steps: String,
        val relatedPids: String
    )

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE dtc_codes (
                code TEXT PRIMARY KEY NOT NULL,
                system TEXT NOT NULL,
                severity INTEGER NOT NULL DEFAULT 2,
                title_ar TEXT NOT NULL,
                title_en TEXT NOT NULL,
                summary_ar TEXT NOT NULL,
                possible_causes TEXT NOT NULL,
                diagnostic_steps TEXT NOT NULL,
                related_pids TEXT NOT NULL,
                manufacturer TEXT,
                model_year_from INTEGER,
                model_year_to INTEGER,
                updated_at INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_dtc_system ON dtc_codes(system)")
        db.execSQL("CREATE INDEX idx_dtc_severity ON dtc_codes(severity)")
        db.execSQL("""
            CREATE TABLE scan_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                vehicle_vin TEXT,
                scanned_at INTEGER NOT NULL,
                protocol TEXT,
                adapter_name TEXT,
                battery_voltage REAL,
                dtc_count INTEGER NOT NULL DEFAULT 0,
                scan_status TEXT NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE scan_codes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                scan_id INTEGER NOT NULL,
                dtc_code TEXT NOT NULL,
                ecu_address TEXT,
                code_status TEXT NOT NULL,
                FOREIGN KEY(scan_id) REFERENCES scan_history(id) ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_scan_codes_scan ON scan_codes(scan_id)")
        db.execSQL("CREATE INDEX idx_scan_codes_code ON scan_codes(dtc_code)")
        seed(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Additive catalogue migration: preserve all saved scans and user history.
        if (oldVersion < 2) seed(db)
    }

    private fun seed(db: SQLiteDatabase) {
        val entries = listOf(
            Entry("P0301", "Powertrain", 3, "اختلال احتراق الأسطوانة الأولى",
                "Cylinder 1 Misfire Detected", "رصدت وحدة التحكم اختلال احتراق في الأسطوانة الأولى.",
                "شمعة إشعال أو ملف إشعال أو بخاخ أو تسريب هواء أو ضعف ضغط الأسطوانة.",
                "افحص شمعة الإشعال والملف والبخاخ، ثم اختبر ضغط الأسطوانة عند الحاجة.",
                "01-0C,01-05,01-11"),
            Entry("P0420", "Powertrain", 2, "كفاءة المحول الحفاز أقل من الحد",
                "Catalyst System Efficiency Below Threshold", "كفاءة نظام المحول الحفاز أقل من الحد الذي تتوقعه وحدة التحكم.",
                "المحول الحفاز أو حساس أكسجين أو تسريب عادم أو اختلال احتراق.",
                "افحص تسريب العادم وحساسات الأكسجين وبيانات الإطار المجمد قبل استبدال المحول.",
                "01-05,01-0C,01-14,01-15"),
            Entry("P0171", "Powertrain", 2, "خليط الوقود فقير في البنك الأول",
                "System Too Lean Bank 1", "تصحيحات الوقود تشير إلى خليط هواء/وقود فقير.",
                "تسريب هواء أو ضغط وقود منخفض أو MAF متسخ أو تسريب فاكيوم.",
                "افحص مجرى السحب والتسريبات وMAF وضغط الوقود وقيم Fuel Trim.",
                "01-06,01-07,01-10"),
            Entry("C0035", "Chassis", 2, "خلل دائرة حساس سرعة العجلة الأمامية اليسرى",
                "Left Front Wheel Speed Sensor Circuit", "خلل في دائرة حساس سرعة العجلة؛ يتطلب الوصول إلى وحدة ABS.",
                "الحساس أو الأسلاك أو الموصل أو حلقة قراءة السرعة.",
                "اقرأ وحدة ABS بأداة متوافقة، وافحص الأسلاك والموصل وإشارة الحساس.",
                ""),
            Entry("U0100", "Network", 3, "فقد الاتصال مع وحدة التحكم بالمحرك",
                "Lost Communication With ECM/PCM", "فقدت وحدة إلكترونية الاتصال بوحدة التحكم بالمحرك.",
                "انخفاض جهد البطارية أو خلل CAN أو فيوز أو تغذية/أرضي أو وحدة تحكم.",
                "افحص البطارية والفيوزات والتغذية والأرضي وشبكة CAN قبل اتهام وحدة التحكم.",
                "01-42"),
            Entry("P0101", "Powertrain", 2, "نطاق/أداء حساس كتلة الهواء غير صحيح",
                "Mass Air Flow Sensor Range/Performance", "إشارة حساس MAF لا تتوافق مع ظروف تشغيل المحرك المتوقعة.",
                "اتساخ الحساس أو تسريب هواء بعد الحساس أو فلتر مسدود أو خلل أسلاك.",
                "افحص مجرى السحب والفلتر والتسريبات وموصل MAF وقارن القراءة بالحمل وRPM.",
                "01-0C,01-0D,01-10,01-11"),
            Entry("P0113", "Powertrain", 2, "إشارة حرارة هواء السحب مرتفعة كهربائياً",
                "Intake Air Temperature Sensor 1 Circuit High", "تقرأ وحدة التحكم درجة حرارة هواء سحب منخفضة جداً كهربائياً.",
                "فصل موصل الحساس أو قطع الأسلاك أو خلل الحساس.",
                "افحص الموصل والأسلاك وقارن قراءة IAT بدرجة حرارة الجو والمحرك البارد.",
                "01-0F"),
            Entry("P0128", "Powertrain", 2, "حرارة سائل التبريد أقل من حرارة التنظيم",
                "Coolant Thermostat Below Regulating Temperature", "لم يصل المحرك إلى درجة حرارة التشغيل المتوقعة ضمن الظروف المحددة.",
                "ثرموستات عالق مفتوحاً أو حساس حرارة أو مستوى سائل تبريد غير صحيح.",
                "تحقق من مستوى السائل والتسريبات وقراءة ECT وأداء الثرموستات.",
                "01-05,01-0C"),
            Entry("P0172", "Powertrain", 2, "خليط الوقود غني في البنك الأول",
                "System Too Rich Bank 1", "تشير تصحيحات الوقود إلى زيادة الوقود أو نقص الهواء في البنك الأول.",
                "ضغط وقود مرتفع أو بخاخ يسرّب أو MAF أو حساس أكسجين أو صمام تطهير.",
                "راجع STFT وLTFT وMAF وضغط الوقود وتسريب البخاخات قبل تبديل القطع.",
                "01-06,01-07,01-10,01-14"),
            Entry("P0300", "Powertrain", 3, "اختلال احتراق عشوائي/متعدد الأسطوانات",
                "Random/Multiple Cylinder Misfire Detected", "رصدت وحدة التحكم اختلال احتراق في أكثر من أسطوانة أو بصورة عشوائية.",
                "شمعات أو ملفات إشعال أو وقود أو تسريب هواء أو ضعف ضغط أو توقيت.",
                "افحص عدادات misfire والشرارة والوقود والتسريبات والضغط؛ أوقف القيادة إذا كان ضوء المحرك يومض.",
                "01-0C,01-05,01-11"),
            Entry("P0335", "Powertrain", 3, "خلل دائرة حساس موضع عمود المرفق",
                "Crankshaft Position Sensor A Circuit", "لا تستقبل وحدة التحكم إشارة صحيحة من حساس عمود المرفق.",
                "حساس أو أسلاك أو موصل أو عجلة إشارة أو مشكلة تغذية.",
                "افحص الموصل والتغذية والأسلاك وشكل الإشارة بجهاز قياس مناسب.",
                "01-0C"),
            Entry("P0401", "Powertrain", 2, "تدفق إعادة تدوير غاز العادم غير كافٍ",
                "Exhaust Gas Recirculation Flow Insufficient", "التدفق المرصود في نظام EGR أقل من المتوقع.",
                "ممرات EGR مسدودة أو صمام عالق أو خلل تحكم/حساس.",
                "افحص ممرات EGR والصمام والتحكم والقراءات المرتبطة قبل الاستبدال.",
                "01-0C,01-05"),
            Entry("P0442", "Powertrain", 1, "تسريب صغير في نظام تبخير الوقود",
                "Evaporative Emission System Small Leak Detected", "اكتشف النظام تسريباً صغيراً في منظومة EVAP.",
                "غطاء وقود غير محكم أو خرطوم أو صمام أو علبة فحم متضررة.",
                "افحص غطاء الوقود والخراطيم والوصلات؛ استخدم اختبار دخان EVAP عند الحاجة.",
                "01-0C"),
            Entry("P0455", "Powertrain", 2, "تسريب كبير في نظام تبخير الوقود",
                "Evaporative Emission System Leak Detected (Large Leak)", "اكتشف النظام تسريباً كبيراً أو عدم القدرة على إحكام منظومة EVAP.",
                "غطاء وقود مفقود/غير محكم أو خرطوم منفصل أو صمام تطهير/تهوية.",
                "افحص غطاء الوقود والخطوط والصمامات وأجر اختبار إحكام EVAP.",
                "01-0C"),
            Entry("P0500", "Powertrain", 2, "خلل إشارة سرعة المركبة",
                "Vehicle Speed Sensor Malfunction", "إشارة سرعة المركبة مفقودة أو غير منطقية لوحدة التحكم.",
                "حساس سرعة أو أسلاك أو تغذية أو مشكلة شبكة/وحدة ABS حسب تصميم السيارة.",
                "قارن سرعة OBD بسرعة لوحة العدادات واقرأ وحدات ABS عند توفر أداة مناسبة.",
                "01-0D"),
            Entry("P0562", "Powertrain", 3, "جهد النظام الكهربائي منخفض",
                "System Voltage Low", "رصدت وحدة التحكم جهداً كهربائياً أقل من النطاق المتوقع.",
                "بطارية ضعيفة أو توصيلات/أرضي أو دينمو أو سير أو استهلاك كهربائي زائد.",
                "اختبر جهد البطارية في السكون والتشغيل وتحت حمل وافحص الأقطاب والشحن.",
                "01-42"),
            Entry("P0700", "Transmission", 2, "طلبت وحدة ناقل الحركة إضاءة تحذير الأعطال",
                "Transmission Control System Malfunction", "أبلغت وحدة المحرك بوجود عطل مسجل في نظام التحكم بناقل الحركة.",
                "يتطلب قراءة أكواد TCM التفصيلية؛ لا يحدد هذا الرمز وحده سبب العطل.",
                "اقرأ وحدة TCM بأداة تدعم السيارة واحفظ الأكواد والبيانات قبل المسح.",
                "01-0C,01-0D"),
            Entry("P2002", "Powertrain", 2, "كفاءة مرشح جسيمات الديزل أقل من الحد",
                "Diesel Particulate Filter Efficiency Below Threshold", "أداء مرشح جسيمات الديزل أقل من الحد الذي تتوقعه وحدة التحكم.",
                "مرشح DPF أو حساس ضغط تفاضلي أو خراطيمه أو تسريب عادم.",
                "افحص ضغط DPF التفاضلي والحساس والخراطيم وبيانات التجديد وفق تعليمات المصنع.",
                "01-0C,01-0D,01-5C")
        )
        entries.forEach { e ->
            val values = ContentValues().apply {
                put("code", e.code); put("system", e.system); put("severity", e.severity)
                put("title_ar", e.titleAr); put("title_en", e.titleEn)
                put("summary_ar", e.summaryAr); put("possible_causes", e.causes)
                put("diagnostic_steps", e.steps); put("related_pids", e.relatedPids)
                put("updated_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict("dtc_codes", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun find(code: String): Entry? {
        val normalized = code.trim().uppercase()
        if (!normalized.matches(Regex("[PCBU][0-3][0-9A-F]{3}"))) return null
        readableDatabase.query(
            "dtc_codes", null, "code = ?", arrayOf(normalized),
            null, null, null, "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return Entry(
                code = cursor.getString(cursor.getColumnIndexOrThrow("code")),
                system = cursor.getString(cursor.getColumnIndexOrThrow("system")),
                severity = cursor.getInt(cursor.getColumnIndexOrThrow("severity")),
                titleAr = cursor.getString(cursor.getColumnIndexOrThrow("title_ar")),
                titleEn = cursor.getString(cursor.getColumnIndexOrThrow("title_en")),
                summaryAr = cursor.getString(cursor.getColumnIndexOrThrow("summary_ar")),
                causes = cursor.getString(cursor.getColumnIndexOrThrow("possible_causes")),
                steps = cursor.getString(cursor.getColumnIndexOrThrow("diagnostic_steps")),
                relatedPids = cursor.getString(cursor.getColumnIndexOrThrow("related_pids"))
            )
        }
    }

    fun describe(code: String, arabic: Boolean): String? {
        val e = find(code) ?: return null
        return if (arabic) {
            "${e.titleAr}\n${e.summaryAr}\nالأسباب المحتملة: ${e.causes}\nخطوات الفحص: ${e.steps}"
        } else {
            "${e.titleEn}\n${e.causes}\nDiagnostic steps: ${e.steps}"
        }
    }

    fun search(query: String, system: String? = null, severity: Int? = null): List<Entry> {
        val term = "%${query.trim()}%"
        val clauses = mutableListOf("(code LIKE ? OR title_ar LIKE ? OR title_en LIKE ?)")
        val args = mutableListOf(term, term, term)
        if (!system.isNullOrBlank()) { clauses += "system = ?"; args += system }
        if (severity != null) { clauses += "severity = ?"; args += severity.toString() }
        val result = mutableListOf<Entry>()
        readableDatabase.query(
            "dtc_codes", null, clauses.joinToString(" AND "), args.toTypedArray(),
            null, null, "severity DESC, code ASC"
        ).use { c ->
            while (c.moveToNext()) {
                result += Entry(
                    c.getString(c.getColumnIndexOrThrow("code")),
                    c.getString(c.getColumnIndexOrThrow("system")),
                    c.getInt(c.getColumnIndexOrThrow("severity")),
                    c.getString(c.getColumnIndexOrThrow("title_ar")),
                    c.getString(c.getColumnIndexOrThrow("title_en")),
                    c.getString(c.getColumnIndexOrThrow("summary_ar")),
                    c.getString(c.getColumnIndexOrThrow("possible_causes")),
                    c.getString(c.getColumnIndexOrThrow("diagnostic_steps")),
                    c.getString(c.getColumnIndexOrThrow("related_pids"))
                )
            }
        }
        return result
    }
}
