package com.poolamkoo.app

import android.app.DatePickerDialog
import android.content.Context
import android.os.Bundle
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

// --------------------------------------------------
// DATABASE
// --------------------------------------------------

@Entity(tableName = "transactions")
data class MoneyTransaction(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val amount: Long,
    val isIncome: Boolean,
    val category: String,
    val date: String,
    val description: String = ""
)

@Dao
interface TransactionDao {

    @Query("SELECT * FROM transactions ORDER BY date DESC, id DESC")
    fun getAll(): Flow<List<MoneyTransaction>>

    @Insert
    suspend fun insert(item: MoneyTransaction)

    @Update
    suspend fun update(item: MoneyTransaction)

    @Delete
    suspend fun delete(item: MoneyTransaction)

    @Query("SELECT * FROM transactions WHERE isIncome = 0")
    fun expenses(): Flow<List<MoneyTransaction>>

    @Query("SELECT * FROM transactions WHERE isIncome = 1")
    fun incomes(): Flow<List<MoneyTransaction>>
}

@Database(
    entities = [MoneyTransaction::class],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun transactionDao(): TransactionDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun get(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "poolamkoo_database"
                ).build().also {
                    INSTANCE = it
                }
            }
        }
    }
}

// --------------------------------------------------
// NUMBER HELPERS
// --------------------------------------------------

fun persianNumber(value: String): String {
    val english = "0123456789"
    val persian = "۰۱۲۳۴۵۶۷۸۹"

    return value.map {
        val index = english.indexOf(it)
        if (index >= 0) persian[index] else it
    }.joinToString("")
}

fun normalizeDigits(value: String): String {
    return value.map {
        when (it) {
            in '۰'..'۹' ->
                ('0'.code + it.code - '۰'.code).toChar()

            in '٠'..'٩' ->
                ('0'.code + it.code - '٠'.code).toChar()

            else -> it
        }
    }.joinToString("")
}

fun formatMoney(value: Long): String {
    return persianNumber(String.format(Locale.US, "%,d", value))
}

fun formatAmountInput(value: String): String {
    val digits = normalizeDigits(value).filter { it.isDigit() }
    if (digits.isEmpty()) return ""
    val number = digits.toLongOrNull() ?: return digits
    return String.format(Locale.US, "%,d", number)
        .replace(",", "٬")
        .let { persianNumber(it) }
}

fun amountToLong(value: String): Long? {
    val digits = normalizeDigits(value)
        .filter { it.isDigit() }
    return digits.toLongOrNull()
}

// --------------------------------------------------
// GREGORIAN TO JALALI
// --------------------------------------------------

fun gregorianToJalali(
    gy: Int,
    gm: Int,
    gd: Int
): Triple<Int, Int, Int> {

    val monthDays = intArrayOf(
        0, 31, 59, 90, 120, 151,
        181, 212, 243, 273, 304, 334
    )

    val gy2 = if (gm > 2) gy + 1 else gy

    var days = 355666 +
            365 * gy +
            (gy2 + 3) / 4 -
            (gy2 + 99) / 100 +
            (gy2 + 399) / 400 +
            gd +
            monthDays[gm - 1]

    var jy = -1595 + 33 * (days / 12053)
    days %= 12053
    jy += 4 * (days / 1461)
    days %= 1461

    if (days > 365) {
        jy += (days - 1) / 365
        days = (days - 1) % 365
    }

    val jm: Int
    val jd: Int

    if (days < 186) {
        jm = 1 + days / 31
        jd = 1 + days % 31
    } else {
        jm = 7 + (days - 186) / 30
        jd = 1 + (days - 186) % 30
    }

    return Triple(jy, jm, jd)
}

fun persianDate(date: String): String {
    return try {
        val localDate = LocalDate.parse(date)
        val (year, month, day) = gregorianToJalali(
            localDate.year,
            localDate.monthValue,
            localDate.dayOfMonth
        )

        persianNumber(
            "%04d/%02d/%02d".format(
                Locale.US,
                year,
                month,
                day
            )
        )
    } catch (_: Exception) {
        date
    }
}

// --------------------------------------------------
// CUSTOM CATEGORIES
// --------------------------------------------------

data class CustomCategory(
    val name: String,
    val forExpense: Boolean,
    val forIncome: Boolean,
    val icon: String
)

object CategoryStorage {
    private const val PREFS = "poolamkoo_preferences"
    private const val KEY = "custom_categories_v1"

    fun load(context: Context): List<CustomCategory> {
        return try {
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY, "[]") ?: "[]"
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                CustomCategory(
                    name = item.optString("name"),
                    forExpense = item.optBoolean("expense"),
                    forIncome = item.optBoolean("income"),
                    icon = item.optString("icon", "Category")
                ).takeIf { it.name.isNotBlank() && (it.forExpense || it.forIncome) }
            }
        } catch (_: Exception) { emptyList() }
    }

    fun save(context: Context, categories: List<CustomCategory>) {
        val array = JSONArray()
        categories.forEach { category ->
            array.put(JSONObject().apply {
                put("name", category.name)
                put("expense", category.forExpense)
                put("income", category.forIncome)
                put("icon", category.icon)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, array.toString()).apply()
    }
}

fun categoryIcon(key: String): androidx.compose.ui.graphics.vector.ImageVector = when (key) {
    "Restaurant" -> Icons.Filled.Restaurant
    "ShoppingCart" -> Icons.Filled.ShoppingCart
    "DirectionsCar" -> Icons.Filled.DirectionsCar
    "Home" -> Icons.Filled.Home
    "School" -> Icons.Filled.School
    "MedicalServices" -> Icons.Filled.MedicalServices
    "SportsEsports" -> Icons.Filled.SportsEsports
    "Work" -> Icons.Filled.Work
    "Savings" -> Icons.Filled.Savings
    "CardGiftcard" -> Icons.Filled.CardGiftcard
    "FitnessCenter" -> Icons.Filled.FitnessCenter
    else -> Icons.Filled.Category
}

fun defaultCategories(isIncome: Boolean): List<CustomCategory> = if (isIncome) listOf(
    CustomCategory("حقوق", false, true, "Work"),
    CustomCategory("فروش", false, true, "ShoppingCart"),
    CustomCategory("هدیه", false, true, "CardGiftcard"),
    CustomCategory("سرمایه‌گذاری", false, true, "Savings"),
    CustomCategory("سایر", false, true, "Category")
) else listOf(
    CustomCategory("خوراک", true, false, "Restaurant"),
    CustomCategory("حمل‌ونقل", true, false, "DirectionsCar"),
    CustomCategory("خرید", true, false, "ShoppingCart"),
    CustomCategory("قبوض", true, false, "Home"),
    CustomCategory("سلامت", true, false, "MedicalServices"),
    CustomCategory("تفریح", true, false, "SportsEsports"),
    CustomCategory("سایر", true, false, "Category")
)

// --------------------------------------------------
// PIN SECURITY
// --------------------------------------------------

object PinSecurity {

    private const val PREFS = "poolamkoo_security"
    private const val SALT = "pin_salt"
    private const val HASH = "pin_hash"

    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(
            normalizeDigits(pin).toCharArray(),
            salt,
            120000,
            256
        )

        return SecretKeyFactory
            .getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec)
            .encoded
    }

    fun hasPin(context: Context): Boolean {
        return context.getSharedPreferences(
            PREFS,
            Context.MODE_PRIVATE
        ).contains(HASH)
    }

    fun savePin(context: Context, pin: String) {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)

        val hashed = hash(pin, salt)

        context.getSharedPreferences(
            PREFS,
            Context.MODE_PRIVATE
        ).edit()
            .putString(SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(HASH, Base64.encodeToString(hashed, Base64.NO_WRAP))
            .apply()
    }

    fun verify(context: Context, pin: String): Boolean {
        val prefs = context.getSharedPreferences(
            PREFS,
            Context.MODE_PRIVATE
        )

        val saltText = prefs.getString(SALT, null) ?: return false
        val hashText = prefs.getString(HASH, null) ?: return false

        return try {
            val salt = Base64.decode(saltText, Base64.NO_WRAP)
            val savedHash = Base64.decode(hashText, Base64.NO_WRAP)
            val enteredHash = hash(pin, salt)

            MessageDigest.isEqual(savedHash, enteredHash)
        } catch (_: Exception) {
            false
        }
    }


    private const val RECOVERY_SALT = "recovery_salt"
    private const val RECOVERY_HASH = "recovery_hash"

    private fun recoveryHash(code: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(code.filter { it.isLetterOrDigit() }.uppercase().toCharArray(), salt, 160000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    fun hasRecoveryCode(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(RECOVERY_HASH)

    fun createRecoveryCode(context: Context): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        val raw = (1..12).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val hashed = recoveryHash(raw, salt)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(RECOVERY_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(RECOVERY_HASH, Base64.encodeToString(hashed, Base64.NO_WRAP))
            .apply()
        return raw.chunked(4).joinToString("-")
    }

    fun verifyRecoveryCode(context: Context, code: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return try {
            val salt = Base64.decode(prefs.getString(RECOVERY_SALT, null) ?: return false, Base64.NO_WRAP)
            val saved = Base64.decode(prefs.getString(RECOVERY_HASH, null) ?: return false, Base64.NO_WRAP)
            MessageDigest.isEqual(saved, recoveryHash(code, salt))
        } catch (_: Exception) { false }
    }
}

// --------------------------------------------------
// ACTIVITY
// --------------------------------------------------

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            PoolamKooApp()
        }
    }
}

// --------------------------------------------------
// COLORS
// --------------------------------------------------

private val Navy = Color(0xFF092B63)
private val NavyLight = Color(0xFF315A91)
private val Green = Color(0xFF08A879)
private val GreenSoft = Color(0xFFE0F8EF)
private val Red = Color(0xFFE52F5B)
private val RedSoft = Color(0xFFFFE8EF)
private val BackgroundLight = Color(0xFFF2F5FD)
private val SurfaceLight = Color(0xFFFFFFFF)
private val TextDark = Color(0xFF14233A)
private val Muted = Color(0xFF8491A7)

// --------------------------------------------------
// APP ROOT
// --------------------------------------------------

@Composable
fun PoolamKooApp() {

    val context = LocalContext.current
    val database = remember { AppDatabase.get(context) }
    val dao = database.transactionDao()
    val scope = rememberCoroutineScope()

    val transactions by dao.getAll()
        .collectAsState(initial = emptyList())

    var unlocked by remember { mutableStateOf(false) }
    var showPinSetup by remember {
        mutableStateOf(!PinSecurity.hasPin(context))
    }

    val preferences = remember {
        context.getSharedPreferences(
            "poolamkoo_preferences",
            Context.MODE_PRIVATE
        )
    }

    var darkMode by remember {
        mutableStateOf(preferences.getBoolean("dark_mode", false))
    }
    var customCategories by remember { mutableStateOf(CategoryStorage.load(context)) }

    val colors = if (darkMode) {
        darkColorScheme(
            primary = Color(0xFF55C9A5),
            secondary = Color(0xFF8BCDB8),
            background = Color(0xFF0D1B2E),
            surface = Color(0xFF1A3049),
            onBackground = Color(0xFFF0F5FC),
            onSurface = Color(0xFFF0F5FC),
            onSurfaceVariant = Color(0xFFC2D0E1),
            surfaceVariant = Color(0xFF29435F),
            outline = Color(0xFF526B86),
            outlineVariant = Color(0xFF3B536D),
            error = Color(0xFFFF8298)
        )
    } else {
        lightColorScheme(
            primary = Navy,
            secondary = Green,
            background = BackgroundLight,
            surface = SurfaceLight,
            onBackground = TextDark,
            onSurface = TextDark,
            error = Red
        )
    }

    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl
    ) {
        MaterialTheme(colorScheme = colors) {

            if (!unlocked) {
                PinScreen(
                    isSetup = showPinSetup,
                    onSuccess = {
                        unlocked = true
                        showPinSetup = false
                    }
                )
            } else {
                MainScreen(
                    transactions = transactions,
                    onAdd = { item ->
                        scope.launch { dao.insert(item) }
                    },
                    onDelete = { item ->
                        scope.launch { dao.delete(item) }
                    },
                    onUpdate = { item ->
                        scope.launch { dao.update(item) }
                    },
                    darkMode = darkMode,
                    customCategories = customCategories,
                    onCategoriesChange = {
                        customCategories = it
                        CategoryStorage.save(context, it)
                    },
                    onDarkModeChange = {
                        darkMode = it
                        preferences.edit()
                            .putBoolean("dark_mode", it)
                            .apply()
                    },
                    onLock = {
                        if (PinSecurity.hasPin(context)) {
                            unlocked = false
                        }
                    }
                )
            }
        }
    }
}

// --------------------------------------------------
// COMMON UI
// --------------------------------------------------

@Composable
fun AppLogo(
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 84.dp
) {
    Image(
        painter = painterResource(id = R.drawable.poolamkoo_logo),
        contentDescription = "لوگوی پولام‌کو",
        modifier = modifier.size(size),
        contentScale = ContentScale.Fit
    )
}

@Composable
fun SectionTitle(
    title: String,
    subtitle: String? = null
) {
    Column {
        Text(
            text = title,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )

        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = Muted
            )
        }
    }
}

@Composable
fun AmountText(
    amount: Long,
    color: Color = MaterialTheme.colorScheme.onSurface,
    size: androidx.compose.ui.unit.TextUnit = 20.sp,
    signed: Boolean = false
) {
    val sign = if (signed) if (color == Green) "+" else "−" else ""
    Text(
        text = sign + formatMoney(amount),
        color = color,
        fontSize = size,
        fontWeight = FontWeight.ExtraBold,
        style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)
    )
}

// علامت مثبت/منفی بعد از مبلغ نمایش داده می‌شود.
@Composable
fun BalanceAmountText(
    amount: Long,
    size: androidx.compose.ui.unit.TextUnit = 20.sp
) {
    val positive = amount >= 0L
    val lightTheme = MaterialTheme.colorScheme.background == BackgroundLight
    val amountColor = when {
        positive && lightTheme -> Color(0xFF16845F)
        positive -> Color(0xFF63E0B3)
        lightTheme -> Color(0xFFC62838)
        else -> Color(0xFFFF829F)
    }
    val absoluteAmount = if (amount == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(amount)
    val sign = if (positive) "+" else "−"

    Row(verticalAlignment = Alignment.CenterVertically) {
        // LTR isolate: digits first, then the sign, even inside an RTL Persian layout.
        Text(
            text = "\u2066${formatMoney(absoluteAmount)} $sign\u2069",
            color = amountColor,
            fontSize = size,
            fontWeight = FontWeight.ExtraBold,
            style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)
        )
        Spacer(Modifier.width(5.dp))
        Text("تومان", color = amountColor, fontSize = (size.value - 6).sp)
    }
}

@Composable
fun DeveloperFooter() {
    Text(
        text = "Developed by Amin",
        color = if (MaterialTheme.colorScheme.background == BackgroundLight) Color(0xFF526987) else Color(0xFFB8C9E0),
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.7.sp
    )
}

// --------------------------------------------------
// PIN SCREEN
// --------------------------------------------------

@Composable
fun PinScreen(
    isSetup: Boolean,
    onSuccess: () -> Unit
) {
    val context = LocalContext.current

    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }
    var showConfirmPin by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var showForgot by remember { mutableStateOf(false) }
    var recoveryCode by remember { mutableStateOf("") }
    var resetPin by remember { mutableStateOf("") }
    var resetConfirm by remember { mutableStateOf("") }
    var generatedRecovery by remember { mutableStateOf<String?>(null) }
    var showGeneratedRecovery by remember { mutableStateOf(true) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().heightIn(max = 700.dp),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color.White else Color(0xFF1A3049)
            ),
            elevation = CardDefaults.cardElevation(4.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {

                AppLogo(size = 104.dp)

                Spacer(Modifier.height(12.dp))

                Text(
                    text = "پولام‌کو",
                    fontSize = 29.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(Modifier.height(8.dp))

                Text(
                    text = if (isSetup)
                        "برای حساب خود یک رمز امن تعیین کن"
                    else
                        "برای ورود، رمز خود را وارد کن",
                    color = Muted,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )

                Spacer(Modifier.height(28.dp))

                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        if (
                            it.length <= 12 &&
                            it.all { c ->
                                c in '0'..'9' ||
                                        c in '۰'..'۹' ||
                                        c in '٠'..'٩'
                            }
                        ) {
                            pin = it
                            error = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("رمز عددی") },
                    singleLine = true,
                    shape = RoundedCornerShape(15.dp),
                    visualTransformation = if (showPin)
                        VisualTransformation.None
                    else
                        PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPin = !showPin }) {
                            Icon(
                                imageVector = if (showPin)
                                    Icons.Filled.VisibilityOff
                                else
                                    Icons.Filled.Visibility,
                                contentDescription = "نمایش رمز"
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword
                    )
                )

                if (isSetup) {
                    Spacer(Modifier.height(12.dp))

                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = {
                            if (
                                it.length <= 12 &&
                                it.all { c ->
                                    c in '0'..'9' ||
                                            c in '۰'..'۹' ||
                                            c in '٠'..'٩'
                                }
                            ) {
                                confirmPin = it
                                error = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("تکرار رمز") },
                        singleLine = true,
                        shape = RoundedCornerShape(15.dp),
                        visualTransformation = if (showConfirmPin)
                            VisualTransformation.None
                        else
                            PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    showConfirmPin = !showConfirmPin
                                }
                            ) {
                                Icon(
                                    imageVector = if (showConfirmPin)
                                        Icons.Filled.VisibilityOff
                                    else
                                        Icons.Filled.Visibility,
                                    contentDescription = "نمایش تکرار رمز"
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword
                        )
                    )
                }

                if (generatedRecovery != null) {
                    Spacer(Modifier.height(14.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) GreenSoft else Color(0xFF1D6558)
                        )
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Text("کد بازیابی حساب تو", color = Green, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                "این کد را حتماً در یک جای امن ذخیره کنید. در صورت فراموشی رمز ورود، برای بازیابی دسترسی به برنامه به این کد نیاز خواهید داشت. این کد را در اختیار دیگران قرار ندهید.",
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 11.sp
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (showGeneratedRecovery) generatedRecovery.orEmpty() else "••••-••••-••••",
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Center,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                IconButton(onClick = { showGeneratedRecovery = !showGeneratedRecovery }) {
                                    Icon(
                                        if (showGeneratedRecovery) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = "نمایش یا مخفی‌کردن کد"
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("PoolamKoo Recovery Code", generatedRecovery.orEmpty()))
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Filled.ContentCopy, null)
                                Spacer(Modifier.width(7.dp))
                                Text("کپی کد بازیابی")
                            }
                            Button(onClick = onSuccess, modifier = Modifier.fillMaxWidth()) {
                                Text("کد را ذخیره کردم؛ ورود به برنامه")
                            }
                        }
                    }
                }

                if (error.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp
                    )
                }

                Spacer(Modifier.height(22.dp))

                if (generatedRecovery == null) {
                    Button(
                        onClick = {
                            when {
                                pin.length !in 4..12 -> error = "رمز باید بین ۴ تا ۱۲ رقم باشد"
                                isSetup && pin != confirmPin -> error = "رمز و تکرار آن یکسان نیستند"
                                isSetup -> {
                                    PinSecurity.savePin(context, pin)
                                    generatedRecovery = PinSecurity.createRecoveryCode(context)
                                }
                                PinSecurity.verify(context, pin) -> onSuccess()
                                else -> error = "رمز واردشده اشتباه است"
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(if (isSetup) "ثبت رمز" else "ورود به برنامه", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }


                Spacer(Modifier.height(14.dp))

                if (!isSetup && generatedRecovery == null) {
                    TextButton(onClick = { showForgot = true }) {
                        Text("رمز عبور را فراموش کرده‌ام؟", color = NavyLight)
                    }
                }

                Text(
                    text = "امنیت اطلاعات مالی تو برای ما مهم است",
                    color = Muted,
                    fontSize = 11.sp
                )
            }
        }

        Box(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) { DeveloperFooter() }
    }

    if (showForgot) {
        AlertDialog(
            onDismissRequest = { showForgot = false },
            title = { Text("بازیابی رمز ورود", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("کد بازیابی‌ای را که هنگام راه‌اندازی یا از تنظیمات ساخته‌ای وارد کن.", fontSize = 13.sp)
                    OutlinedTextField(recoveryCode, { recoveryCode = it.uppercase(); error = "" }, modifier = Modifier.fillMaxWidth(), label = { Text("کد بازیابی") }, singleLine = true)
                    PinField(resetPin, { resetPin = it; error = "" }, "رمز جدید", false, {})
                    PinField(resetConfirm, { resetConfirm = it; error = "" }, "تکرار رمز جدید", false, {})
                    if (error.isNotBlank()) Text(error, color = Red, fontSize = 12.sp)
                }
            },
            confirmButton = {
                Button(onClick = {
                    when {
                        !PinSecurity.verifyRecoveryCode(context, recoveryCode) -> error = "کد بازیابی معتبر نیست"
                        resetPin.length !in 4..12 || !normalizeDigits(resetPin).all { it.isDigit() } -> error = "رمز جدید باید بین ۴ تا ۱۲ رقم باشد"
                        resetPin != resetConfirm -> error = "تکرار رمز جدید یکسان نیست"
                        else -> {
                            PinSecurity.savePin(context, resetPin)
                            showForgot = false
                            recoveryCode = ""
                            resetPin = ""
                            resetConfirm = ""
                            generatedRecovery = PinSecurity.createRecoveryCode(context)
                        }
                    }
                }) { Text("بازیابی و تغییر رمز") }
            },
            dismissButton = { TextButton(onClick = { showForgot = false }) { Text("انصراف") } }
        )
    }
}

// --------------------------------------------------
// MAIN SCREEN
// --------------------------------------------------

@Composable
fun MainScreen(
    transactions: List<MoneyTransaction>,
    onAdd: (MoneyTransaction) -> Unit,
    onDelete: (MoneyTransaction) -> Unit,
    onUpdate: (MoneyTransaction) -> Unit,
    darkMode: Boolean,
    customCategories: List<CustomCategory>,
    onCategoriesChange: (List<CustomCategory>) -> Unit,
    onDarkModeChange: (Boolean) -> Unit,
    onLock: () -> Unit
) {

    var selectedTab by remember { mutableIntStateOf(-1) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingTransaction by remember { mutableStateOf<MoneyTransaction?>(null) }
    var addIncome by remember { mutableStateOf(false) }

    val expenses = transactions.filter { !it.isIncome }
    val incomes = transactions.filter { it.isIncome }

    val totalIncome = incomes.sumOf { it.amount }
    val totalExpense = expenses.sumOf { it.amount }
    val balance = totalIncome - totalExpense

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,

        topBar = {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .background(Brush.horizontalGradient(listOf(Color(0xFF071B3D), Color(0xFF1456B8), Color(0xFF0A2E68))))
                    .padding(horizontal = 18.dp, vertical = 15.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onLock) {
                    Icon(Icons.Filled.Lock, contentDescription = "قفل برنامه", tint = Color.White, modifier = Modifier.size(23.dp))
                }
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text("پولام‌کو", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
                    Text("مدیریت هوشمند پول", color = Color(0xFFDCEBFF), fontSize = 11.sp)
                }
                Spacer(Modifier.width(12.dp))
                AppLogo(size = 52.dp)
            }
        },

        bottomBar = {
                NavigationBar(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp).clip(RoundedCornerShape(24.dp)),
                    containerColor = if (darkMode) Color(0xFF1A3049) else Color.White,
                    contentColor = if (darkMode) Color(0xFFDCE7F5) else Navy,
                    tonalElevation = 8.dp
                ) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Red, selectedTextColor = Red, indicatorColor = Red.copy(alpha = .13f), unselectedIconColor = Muted, unselectedTextColor = Muted),
                    icon = {
                        Icon(Icons.Filled.ReceiptLong, null)
                    },
                    label = { Text("مخارج‌ها") }
                )

                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Green, selectedTextColor = Green, indicatorColor = Green.copy(alpha = .14f), unselectedIconColor = Muted, unselectedTextColor = Muted),
                    icon = {
                        Icon(Icons.Filled.Payments, null)
                    },
                    label = { Text("درآمدها") }
                )

                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Color(0xFF16A6A0), selectedTextColor = Color(0xFF16A6A0), indicatorColor = Color(0xFF16A6A0).copy(alpha = .14f), unselectedIconColor = Muted, unselectedTextColor = Muted),
                    icon = {
                        Icon(Icons.Filled.BarChart, null)
                    },
                    label = { Text("گزارش‌ها") }
                )

                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Color(0xFF7C69D8), selectedTextColor = Color(0xFF7C69D8), indicatorColor = Color(0xFF7C69D8).copy(alpha = .14f), unselectedIconColor = Muted, unselectedTextColor = Muted),
                    icon = {
                        Icon(Icons.Filled.Settings, null)
                    },
                    label = { Text("تنظیمات") }
                )
                }
        },

        floatingActionButton = {
            if (selectedTab == 0 || selectedTab == 1) {
                FloatingActionButton(
                    onClick = {
                        addIncome = selectedTab == 1
                        showAddDialog = true
                    },
                    containerColor = Green,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = "افزودن تراکنش"
                    )
                }
            }
        }
    ) { padding ->

        when (selectedTab) {
            -1 -> DashboardPage(
                modifier = Modifier.padding(padding),
                income = totalIncome,
                expense = totalExpense,
                balance = balance,
                transactionCount = transactions.size,
                onIncome = { selectedTab = 1 },
                onExpense = { selectedTab = 0 },
                onReports = { selectedTab = 2 }
            )
            0 -> TransactionPage(
                modifier = Modifier.padding(padding),
                transactions = expenses,
                isIncome = false,
                balance = balance,
                onDelete = onDelete,
                onEdit = { editingTransaction = it }
            )

            1 -> TransactionPage(
                modifier = Modifier.padding(padding),
                transactions = incomes,
                isIncome = true,
                balance = balance,
                onDelete = onDelete,
                onEdit = { editingTransaction = it }
            )

            2 -> ReportPage(
                modifier = Modifier.padding(padding),
                income = totalIncome,
                expense = totalExpense,
                transactions = transactions
            )

            3 -> SettingsPage(
                modifier = Modifier.padding(padding),
                darkMode = darkMode,
                customCategories = customCategories,
                onCategoriesChange = onCategoriesChange,
                onDarkModeChange = onDarkModeChange,
                onLock = onLock
            )
        }
    }

    if (showAddDialog || editingTransaction != null) {
        val itemToEdit = editingTransaction
        AddTransactionDialog(
            isIncome = itemToEdit?.isIncome ?: addIncome,
            customCategories = customCategories,
            existingTransaction = itemToEdit,
            onDismiss = {
                showAddDialog = false
                editingTransaction = null
            },
            onSave = { item ->
                if (itemToEdit != null) onUpdate(item) else onAdd(item)
                showAddDialog = false
                editingTransaction = null
            }
        )
    }
}

@Composable
fun DashboardPage(
    modifier: Modifier = Modifier,
    income: Long,
    expense: Long,
    balance: Long,
    transactionCount: Int,
    onIncome: () -> Unit,
    onExpense: () -> Unit,
    onReports: () -> Unit
) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("خلاصه حساب", fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.onBackground)
                Text("نمای کلی وضعیت مالی شما", fontSize = 11.sp, color = Muted)
            }
            Surface(shape = CircleShape, color = Green.copy(alpha = .12f)) { Icon(Icons.Filled.AccountBalanceWallet, null, tint = Green, modifier = Modifier.padding(10.dp).size(22.dp)) }
        }
        DashboardWideMetric("مجموع درآمدها", income, balance, true, onIncome)
        DashboardWideMetric("مجموع مخارج", expense, balance, false, onExpense)
        Card(shape = RoundedCornerShape(23.dp), colors = CardDefaults.cardColors(containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color.White else Color(0xFF1A3049)), elevation = CardDefaults.cardElevation(2.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("خلاصه حساب", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.AccountBalanceWallet, null, tint = Color(0xFF16A6C2))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    DashboardBalanceCell("مانده", balance, Color(0xFF2585C7), Modifier.weight(1f))
                    DashboardBalanceCell("مخارج", expense, Red, Modifier.weight(1f))
                    DashboardBalanceCell("درآمدها", income, Green, Modifier.weight(1f))
                }
            }
        }
        Card(onClick = onReports, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color.White else Color(0xFF1A3049))) {
            Row(Modifier.fillMaxWidth().padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(13.dp), color = Green.copy(alpha = .12f)) { Icon(Icons.Filled.InsertChart, null, tint = Green, modifier = Modifier.padding(10.dp)) }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) { Text("گزارش‌های مالی", fontWeight = FontWeight.Bold); Text("روزانه، هفتگی، ماهانه و سالانه", color = Muted, fontSize = 11.sp) }
                Icon(Icons.Filled.ChevronLeft, null, tint = Muted)
            }
        }
        Text("${persianNumber(transactionCount.toString())} تراکنش ثبت‌شده", color = Muted, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun DashboardWideMetric(title: String, amount: Long, balance: Long, isIncome: Boolean, onClick: () -> Unit) {
    val dark = MaterialTheme.colorScheme.background != BackgroundLight
    val accent = if (isIncome) Color(0xFF079C70) else Color(0xFFD92F5B)
    val brush = if (isIncome) {
        if (dark) Brush.horizontalGradient(listOf(Color(0xFF176B59), Color(0xFF0C8A66))) else Brush.horizontalGradient(listOf(Color(0xFFD5F9E8), Color(0xFFA7F0CE)))
    } else {
        if (dark) Brush.horizontalGradient(listOf(Color(0xFF74334F), Color(0xFF98415D))) else Brush.horizontalGradient(listOf(Color(0xFFFFE0E9), Color(0xFFFFC4D3)))
    }
    Card(onClick = onClick, shape = RoundedCornerShape(24.dp), elevation = CardDefaults.cardElevation(3.dp)) {
        Column(Modifier.fillMaxWidth().background(brush).padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (isIncome) Icons.Filled.TrendingUp else Icons.Filled.TrendingDown, null, tint = accent, modifier = Modifier.size(34.dp))
                Spacer(Modifier.weight(1f))
                Text(title, color = if (dark) Color.White else Color(0xFF182B3C), fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
            Text(formatMoney(amount), color = accent, fontWeight = FontWeight.ExtraBold, fontSize = 27.sp, modifier = Modifier.align(Alignment.End), style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr))
            Text("تومان", color = accent, fontSize = 10.sp, modifier = Modifier.align(Alignment.End))
            HorizontalDivider(color = accent.copy(alpha = .24f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("موجودی کل:", color = if (dark) Color(0xFFDCE9E8) else Color(0xFF344A55), fontSize = 11.sp)
                Spacer(Modifier.width(5.dp))
                BalanceAmountText(balance, 13.sp)
            }
        }
    }
}

@Composable
private fun DashboardBalanceCell(title: String, amount: Long, tint: Color, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(13.dp)).background(tint.copy(alpha = .09f)).padding(9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = tint, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Text(formatMoney(amount), color = tint, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        Text("تومان", color = tint.copy(alpha = .8f), fontSize = 8.sp)
    }
}

@Composable
private fun SummaryHeroCard(title: String, amount: Long, tint: Color, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Card(shape = RoundedCornerShape(25.dp), colors = CardDefaults.cardColors(containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color(0xFFE5EDFF) else Color(0xFF203B58))) {
        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(43.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .8f), fontSize = 12.sp)
                Spacer(Modifier.height(5.dp))
                BalanceAmountText(amount, 23.sp)
            }
        }
    }
}

@Composable
private fun DashboardMetricCard(title: String, amount: Long, tint: Color, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = if (tint == Green) { if (MaterialTheme.colorScheme.background == BackgroundLight) GreenSoft else Color(0xFF1D6558) } else { if (MaterialTheme.colorScheme.background == BackgroundLight) RedSoft else Color(0xFF54263B) })) {
        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(27.dp))
            Text(title, color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(formatMoney(amount), color = tint, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
            Text("تومان", color = tint.copy(alpha = .8f), fontSize = 10.sp)
        }
    }
}

// --------------------------------------------------
// TRANSACTION PAGE
// --------------------------------------------------

@Composable
fun TransactionPage(
    modifier: Modifier = Modifier,
    transactions: List<MoneyTransaction>,
    isIncome: Boolean,
    balance: Long,
    onDelete: (MoneyTransaction) -> Unit,
    onEdit: (MoneyTransaction) -> Unit
) {

    val grouped = transactions.groupBy { it.date }
    val lightTheme = MaterialTheme.colorScheme.background == BackgroundLight
    val cardTint = if (isIncome) {
        if (lightTheme) Color(0xFFDDF8EC) else Color(0xFF1D6558)
    } else {
        if (lightTheme) Color(0xFFFFE5EC) else Color(0xFF63324B)
    }
    val accent = if (isIncome) {
        if (lightTheme) Color(0xFF087A55) else Color(0xFF5BE0AE)
    } else {
        if (lightTheme) Color(0xFFC92850) else Color(0xFFFF7899)
    }
    val softText = if (isIncome) {
        if (lightTheme) Color(0xFF176447) else Color(0xFFB7F2D9)
    } else {
        if (lightTheme) Color(0xFF8F2430) else Color(0xFFFFC0D0)
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(
            top = 16.dp,
            bottom = 90.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = cardTint)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .background(Brush.horizontalGradient(if (isIncome) listOf(if (lightTheme) Color(0xFFD8F9E8) else Color(0xFF176B59), if (lightTheme) Color(0xFFA9EFCB) else Color(0xFF0C8A66)) else listOf(if (lightTheme) Color(0xFFFFE1E9) else Color(0xFF74334F), if (lightTheme) Color(0xFFFFC3D2) else Color(0xFF98415D))))
                        .padding(22.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isIncome)
                                Icons.Filled.TrendingUp
                            else
                                Icons.Filled.TrendingDown,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(23.dp)
                        )

                        Spacer(Modifier.width(8.dp))

                        Text(
                            text = if (isIncome)
                                "مجموع درآمدها"
                            else
                                "مجموع مخارج",
                            color = softText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    Text(
                        text = "${formatMoney(transactions.sumOf { it.amount })} تومان",
                        color = accent,
                        fontSize = 31.sp,
                        fontWeight = FontWeight.ExtraBold
                    )

                    Spacer(Modifier.height(15.dp))

                    HorizontalDivider(
                        color = accent.copy(alpha = 0.30f)
                    )

                    Spacer(Modifier.height(12.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "موجودی کل:",
                            color = softText,
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.width(7.dp))
                        BalanceAmountText(balance, 13.sp)
                    }
                }
            }
        }

        item {
            SectionTitle(
                title = if (isIncome) "فهرست درآمدها" else "فهرست مخارج",
                subtitle = "تراکنش‌های ثبت‌شده به ترتیب تاریخ"
            )
        }

        if (transactions.isEmpty()) {
            item {
                EmptyState(
                    message = if (isIncome)
                        "هنوز درآمدی ثبت نکرده‌ای"
                    else
                        "هنوز هزینه‌ای ثبت نکرده‌ای"
                )
            }
        }

        grouped.toSortedMap(
            compareByDescending<String> { it }
        ).forEach { (date, dayTransactions) ->

            item(key = "date_$date") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.CalendarMonth,
                        contentDescription = null,
                        tint = Green,
                        modifier = Modifier.size(17.dp)
                    )

                    Spacer(Modifier.width(7.dp))

                    Text(
                        text = persianDate(date),
                        color = Green,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            items(
                items = dayTransactions,
                key = { it.id }
            ) { transaction ->

                TransactionCard(
                    transaction = transaction,
                    onDelete = { onDelete(transaction) },
                    onEdit = { onEdit(transaction) }
                )
            }
        }
    }
}

// --------------------------------------------------
// TRANSACTION CARD
// --------------------------------------------------

@Composable
fun TransactionCard(
    transaction: MoneyTransaction,
    onDelete: () -> Unit,
    onEdit: () -> Unit
) {

    var showDeleteConfirm by remember { mutableStateOf(false) }

    val accent = if (transaction.isIncome) Green else Red
    val soft = if (transaction.isIncome) GreenSoft else RedSoft

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color.White else Color(0xFF1A3049)
        ),
        elevation = CardDefaults.cardElevation(3.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (MaterialTheme.colorScheme.background == BackgroundLight) soft
                    else accent.copy(alpha = 0.18f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (transaction.isIncome)
                        Icons.Filled.ArrowUpward
                    else
                        Icons.Filled.ArrowDownward,
                    contentDescription = null,
                    tint = accent
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = transaction.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(Modifier.height(5.dp))

                Text(
                    text = transaction.category,
                    fontSize = 11.sp,
                    color = Muted
                )

                if (transaction.description.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = transaction.description,
                        fontSize = 11.sp,
                        color = Muted,
                        maxLines = 1
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = (if (transaction.isIncome) "+" else "−") + formatMoney(transaction.amount),
                    color = accent,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 17.sp,
                    style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)
                )

                Text(
                    text = "تومان",
                    color = Muted,
                    fontSize = 10.sp
                )
            }

            Spacer(Modifier.width(8.dp))

            IconButton(
                onClick = onEdit
            ) {
                Icon(
                    Icons.Filled.Edit,
                    contentDescription = "ویرایش تراکنش",
                    tint = Color(0xFF2878C8),
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(
                onClick = { showDeleteConfirm = true }
            ) {
                Icon(
                    Icons.Filled.DeleteOutline,
                    contentDescription = "حذف تراکنش",
                    tint = Muted,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("حذف تراکنش") },
            text = { Text("از حذف این تراکنش مطمئنی؟") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    }
                ) {
                    Text("حذف", color = Red)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirm = false }
                ) {
                    Text("انصراف")
                }
            }
        )
    }
}

// --------------------------------------------------
// ADD TRANSACTION
// --------------------------------------------------

@Composable
fun AddTransactionDialog(
    isIncome: Boolean,
    customCategories: List<CustomCategory>,
    existingTransaction: MoneyTransaction? = null,
    onDismiss: () -> Unit,
    onSave: (MoneyTransaction) -> Unit
) {

    val context = LocalContext.current

    var title by remember { mutableStateOf(existingTransaction?.title ?: "") }
    var amount by remember { mutableStateOf(existingTransaction?.let { formatAmountInput(it.amount.toString()) } ?: "") }
    var category by remember {
        mutableStateOf(existingTransaction?.category ?: if (isIncome) "حقوق" else "سایر")
    }
    var description by remember { mutableStateOf(existingTransaction?.description ?: "") }
    var error by remember { mutableStateOf("") }

    var selectedDate by remember {
        mutableStateOf(existingTransaction?.date ?: LocalDate.now().toString())
    }

    var expanded by remember { mutableStateOf(false) }

    val categories = defaultCategories(isIncome) + customCategories.filter {
        if (isIncome) it.forIncome else it.forExpense
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = if (existingTransaction != null) "ویرایش ${if (isIncome) "درآمد" else "هزینه"}"
                else if (isIncome) "ثبت درآمد جدید" else "ثبت هزینه جدید",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(11.dp)
            ) {

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("عنوان تراکنش") },
                    leadingIcon = {
                        Icon(Icons.Filled.Edit, null)
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )

                OutlinedTextField(
                    value = amount,
                    onValueChange = {
                        amount = formatAmountInput(it)
                        error = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("مبلغ به تومان") },
                    leadingIcon = {
                        Icon(Icons.Filled.Payments, null)
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number
                    )
                )

                Text(
                    text = "دسته‌بندی",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )

                Box {
                    OutlinedButton(
                        onClick = { expanded = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Filled.Category, null)
                        Spacer(Modifier.width(8.dp))
                        Text(category)
                        Spacer(Modifier.weight(1f))
                        Icon(Icons.Filled.ArrowDropDown, null)
                    }

                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        categories.forEach { item ->
                            DropdownMenuItem(
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(categoryIcon(item.icon), null, modifier = Modifier.size(19.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(item.name)
                                    }
                                },
                                onClick = {
                                    category = item.name
                                    expanded = false
                                }
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        val today = LocalDate.parse(selectedDate)

                        DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                selectedDate = LocalDate.of(
                                    year,
                                    month + 1,
                                    day
                                ).toString()
                            },
                            today.year,
                            today.monthValue - 1,
                            today.dayOfMonth
                        ).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Filled.CalendarMonth, null)
                    Spacer(Modifier.width(8.dp))
                    Text("تاریخ: ${persianDate(selectedDate)}")
                }

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("توضیحات (اختیاری)") },
                    leadingIcon = {
                        Icon(Icons.Filled.Notes, null)
                    },
                    minLines = 2,
                    shape = RoundedCornerShape(14.dp)
                )

                if (error.isNotEmpty()) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalizedAmount = amountToLong(amount)

                    when {
                        title.isBlank() -> {
                            error = "عنوان تراکنش را وارد کن"
                        }

                        normalizedAmount == null ||
                                normalizedAmount <= 0 -> {
                            error = "مبلغ معتبر وارد کن"
                        }

                        else -> {
                            onSave(
                                MoneyTransaction(
                                    id = existingTransaction?.id ?: 0,
                                    title = title.trim(),
                                    amount = normalizedAmount,
                                    isIncome = isIncome,
                                    category = category,
                                    date = selectedDate,
                                    description = description.trim()
                                )
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (existingTransaction != null) "ذخیره تغییرات" else "ثبت تراکنش")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("انصراف")
            }
        }
    )
}

// --------------------------------------------------
// REPORTS
// --------------------------------------------------

@Composable
fun ReportPage(
    modifier: Modifier = Modifier,
    income: Long,
    expense: Long,
    transactions: List<MoneyTransaction>
) {
    val today = LocalDate.now()
    val jalaliToday = gregorianToJalali(today.year, today.monthValue, today.dayOfMonth)
    var selectedPeriod by remember { mutableStateOf("ماهانه") }

    val monthStart = remember(today) {
        (0L..35L).map { today.minusDays(it) }.firstOrNull { date ->
            val j = gregorianToJalali(date.year, date.monthValue, date.dayOfMonth)
            j.first == jalaliToday.first && j.second == jalaliToday.second && j.third == 1
        } ?: today.withDayOfMonth(1)
    }
    val yearStart = remember(today) {
        (0L..370L).map { today.minusDays(it) }.firstOrNull { date ->
            val j = gregorianToJalali(date.year, date.monthValue, date.dayOfMonth)
            j.first == jalaliToday.first && j.second == 1 && j.third == 1
        } ?: LocalDate.of(today.year, 3, 21)
    }
    val weekStart = today.minusDays(((today.dayOfWeek.value + 1) % 7).toLong())
    val rangeStart = when (selectedPeriod) {
        "روزانه" -> today
        "هفتگی" -> weekStart
        "ماهانه" -> monthStart
        else -> yearStart
    }
    val rangeEnd = today
    val periodTransactions = transactions.filter { item ->
        val date = runCatching { LocalDate.parse(item.date) }.getOrNull()
        date != null && !date.isBefore(rangeStart) && !date.isAfter(rangeEnd)
    }.sortedWith(compareByDescending<MoneyTransaction> { it.date }.thenByDescending { it.id })
    val periodIncome = periodTransactions.filter { it.isIncome }.sumOf { it.amount }
    val periodExpense = periodTransactions.filter { !it.isIncome }.sumOf { it.amount }
    val topExpenses = periodTransactions.filter { !it.isIncome }.groupBy { it.category }
        .mapValues { it.value.sumOf(MoneyTransaction::amount) }.toList().sortedByDescending { it.second }.take(5)
    val jalaliMonthNames = listOf("فروردین", "اردیبهشت", "خرداد", "تیر", "مرداد", "شهریور", "مهر", "آبان", "آذر", "دی", "بهمن", "اسفند")
    val monthlyBreakdown = (1..jalaliToday.second).map { month ->
        val monthItems = transactions.filter { item ->
            val date = runCatching { LocalDate.parse(item.date) }.getOrNull()
            date != null && runCatching { gregorianToJalali(date.year, date.monthValue, date.dayOfMonth) }.getOrNull()?.let { it.first == jalaliToday.first && it.second == month } == true
        }
        Triple(month, monthItems.filter { it.isIncome }.sumOf { it.amount }, monthItems.filter { !it.isIncome }.sumOf { it.amount })
    }
    val jStart = gregorianToJalali(rangeStart.year, rangeStart.monthValue, rangeStart.dayOfMonth)
    val jEnd = gregorianToJalali(rangeEnd.year, rangeEnd.monthValue, rangeEnd.dayOfMonth)
    val rangeLabel = when (selectedPeriod) {
        "روزانه" -> "%04d/%02d/%02d".format(Locale.US, jStart.first, jStart.second, jStart.third)
        "هفتگی" -> "%02d/%02d تا %02d/%02d".format(Locale.US, jStart.second, jStart.third, jEnd.second, jEnd.third)
        "ماهانه" -> "%04d/%02d".format(Locale.US, jalaliToday.first, jalaliToday.second)
        else -> "سال ${persianNumber(jalaliToday.first.toString())}"
    }

    LazyColumn(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(top = 18.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { SectionTitle("گزارش‌های مالی", "گزارش روزانه، هفتگی، ماهانه و سالانه") }
        item {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(if (MaterialTheme.colorScheme.background == BackgroundLight) Color(0xFFE5ECF8) else Color(0xFF203A56)).padding(5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("روزانه", "هفتگی", "ماهانه", "سالانه").forEach { period ->
                    val active = selectedPeriod == period
                    Surface(modifier = Modifier.weight(1f).clip(RoundedCornerShape(13.dp)).clickable { selectedPeriod = period }, color = if (active) Green else Color.Transparent, shape = RoundedCornerShape(13.dp), shadowElevation = if (active) 3.dp else 0.dp) {
                        Text(period, Modifier.padding(vertical = 12.dp), textAlign = TextAlign.Center, color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
        }
        item {
            Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color.White else Color(0xFF1A3049)), elevation = CardDefaults.cardElevation(3.dp)) {
                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CalendarMonth, null, tint = Green)
                        Spacer(Modifier.width(8.dp))
                        Text(rangeLabel, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Spacer(Modifier.weight(1f))
                        Text(selectedPeriod, color = Green, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PeriodSummary("درآمدها", periodIncome, Green, Modifier.weight(1f))
                        PeriodSummary("مخارج", periodExpense, Red, Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).background(if (MaterialTheme.colorScheme.background == BackgroundLight) Color(0xFFFFE1E8) else Color(0xFF492334))) {
                        val reportGreen = if (MaterialTheme.colorScheme.background == BackgroundLight) Color(0xFF087A55) else Color(0xFF20D39A)
                        val reportRed = if (MaterialTheme.colorScheme.background == BackgroundLight) Color(0xFFC51F48) else Color(0xFFFF5277)
                        if (periodIncome > 0) Box(Modifier.weight(periodIncome.toFloat()).fillMaxHeight().background(reportGreen))
                        if (periodExpense > 0) Box(Modifier.weight(periodExpense.toFloat()).fillMaxHeight().background(reportRed))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(9.dp).background(if (MaterialTheme.colorScheme.background == BackgroundLight) Color(0xFF087A55) else Color(0xFF20D39A), CircleShape)); Spacer(Modifier.width(6.dp)); Text("درآمد", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                        Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(9.dp).background(if (MaterialTheme.colorScheme.background == BackgroundLight) Color(0xFFC51F48) else Color(0xFFFF5277), CircleShape)); Spacer(Modifier.width(6.dp)); Text("مخارج", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
        if (selectedPeriod == "ماهانه") {
            item { SectionTitle("درآمد و مخارج ماه‌های سال", "مجموع درآمد و هزینه هر ماه به‌صورت جداگانه") }
            items(monthlyBreakdown.asReversed(), key = { "monthly_${it.first}" }) { month ->
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(2.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("${jalaliMonthNames[month.first - 1]} ${persianNumber(jalaliToday.first.toString())}", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            PeriodSummary("مجموع درآمد", month.second, Green, Modifier.weight(1f))
                            PeriodSummary("مجموع مخارج", month.third, Red, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        item { SectionTitle("بیشترین مخارج", "پنج دسته با بیشترین هزینه در این بازه") }
        if (topExpenses.isEmpty()) item { EmptyState("در این بازه هنوز تراکنشی ثبت نشده است") }
        else items(topExpenses) { entry ->
            Card(shape = RoundedCornerShape(17.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Category, null, tint = Red)
                        Spacer(Modifier.width(9.dp))
                        Text(entry.first, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Text("${formatMoney(entry.second)} تومان", color = Red, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Red.copy(alpha = .12f))) {
                        Box(Modifier.fillMaxWidth((entry.second.toFloat() / maxOf(topExpenses.first().second, 1L)).coerceIn(0f, 1f)).fillMaxHeight().background(Red, CircleShape))
                    }
                }
            }
        }
        item { SectionTitle("تراکنش‌های این دوره", "${persianNumber(periodTransactions.size.toString())} تراکنش ثبت‌شده") }
        if (periodTransactions.isEmpty()) item { EmptyState("تراکنشی برای نمایش وجود ندارد") }
        else items(periodTransactions, key = { "report_${it.id}" }) { transaction ->
            Card(shape = RoundedCornerShape(17.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background((if (transaction.isIncome) Green else Red).copy(alpha = .12f)), contentAlignment = Alignment.Center) {
                        Icon(if (transaction.isIncome) Icons.Filled.TrendingUp else Icons.Filled.TrendingDown, null, tint = if (transaction.isIncome) Green else Red)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) { Text(transaction.title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface); Text("${transaction.category} • ${persianDate(transaction.date)}", color = Muted, fontSize = 10.sp) }
                    AmountText(transaction.amount, if (transaction.isIncome) Green else Red, 13.sp, signed = true)
                }
            }
        }
    }
}

@Composable
private fun PeriodSummary(title: String, amount: Long, tint: Color, modifier: Modifier = Modifier) {
    val lightTheme = MaterialTheme.colorScheme.background == BackgroundLight
    val isIncome = tint == Green
    val strongTint = when {
        isIncome && lightTheme -> Color(0xFF087A55)
        isIncome -> Color(0xFF20D39A)
        lightTheme -> Color(0xFFC51F48)
        else -> Color(0xFFFF5277)
    }
    val panelColor = when {
        isIncome && lightTheme -> Color(0xFFDDF7EA)
        isIncome -> Color(0xFF103D35)
        lightTheme -> Color(0xFFFFE1E8)
        else -> Color(0xFF492334)
    }
    Column(modifier.clip(RoundedCornerShape(15.dp)).background(panelColor).padding(12.dp)) {
        Text(title, color = strongTint, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.height(6.dp))
        Text(formatMoney(amount), color = strongTint, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr))
        Text("تومان", color = strongTint, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

// --------------------------------------------------
// REPORT CARDS
// --------------------------------------------------

@Composable
fun ReportCard(
    title: String,
    amount: Long,
    color: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    signedBalance: Boolean = false
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(19.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(color.copy(alpha = 0.13f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(24.dp)
                )
            }

            Spacer(Modifier.width(13.dp))

            Column {
                Text(
                    text = title,
                    color = Muted,
                    fontSize = 12.sp
                )

                Spacer(Modifier.height(5.dp))

                if (signedBalance) {
                    BalanceAmountText(amount, 19.sp)
                } else {
                    AmountText(
                        amount = amount,
                        color = color,
                        size = 19.sp
                    )
                }
            }
        }
    }
}

@Composable
fun SmallReportCard(
    title: String,
    amount: Long,
    color: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(17.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp)
        ) {
            Text(
                text = title,
                color = Muted,
                fontSize = 12.sp
            )

            Spacer(Modifier.height(9.dp))

            Text(
                text = formatMoney(amount),
                color = color,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )

            Text(
                text = "تومان",
                color = Muted,
                fontSize = 10.sp
            )
        }
    }
}

// --------------------------------------------------
// SETTINGS
// --------------------------------------------------

@Composable
fun SettingsPage(
    modifier: Modifier = Modifier,
    darkMode: Boolean,
    customCategories: List<CustomCategory>,
    onCategoriesChange: (List<CustomCategory>) -> Unit,
    onDarkModeChange: (Boolean) -> Unit,
    onLock: () -> Unit
) {

    var showChangePin by remember { mutableStateOf(false) }
    var showCategoryManager by remember { mutableStateOf(false) }
    var showRecoveryManager by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)
    ) {

        SectionTitle(
            title = "تنظیمات",
            subtitle = "مدیریت ظاهر و امنیت برنامه"
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(19.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color.White else Color(0xFF1A3049)
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(17.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsIcon(
                    icon = Icons.Filled.DarkMode,
                    tint = NavyLight
                )

                Spacer(Modifier.width(12.dp))

                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "حالت تاریک",
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(Modifier.height(4.dp))

                    Text(
                        text = "تغییر رنگ‌بندی برنامه",
                        color = Muted,
                        fontSize = 11.sp
                    )
                }

                Switch(
                    checked = darkMode,
                    onCheckedChange = onDarkModeChange
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(19.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color.White else Color(0xFF1A3049)
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(17.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsIcon(
                    icon = Icons.Filled.Password,
                    tint = Green
                )

                Spacer(Modifier.width(12.dp))

                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "تغییر رمز ورود",
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(Modifier.height(4.dp))

                    Text(
                        text = "مدیریت رمز عددی برنامه",
                        color = Muted,
                        fontSize = 11.sp
                    )
                }

                IconButton(
                    onClick = { showChangePin = true }
                ) {
                    Icon(
                        Icons.Filled.ChevronLeft,
                        contentDescription = "تغییر رمز"
                    )
                }
            }
        }

        SettingsActionCard(
            icon = Icons.Filled.Category,
            tint = NavyLight,
            title = "مدیریت دسته‌بندی‌ها",
            subtitle = "ساخت و شخصی‌سازی دسته‌بندی درآمد و مخارج",
            onClick = { showCategoryManager = true }
        )

        SettingsActionCard(
            icon = Icons.Filled.Key,
            tint = Color(0xFFB7791F),
            title = "ساخت کد بازیابی جدید",
            subtitle = "برای مواقعی که رمز ورود را فراموش می‌کنی",
            onClick = { showRecoveryManager = true }
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(19.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (MaterialTheme.colorScheme.background == BackgroundLight) Color.White else Color(0xFF1A3049)
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(17.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsIcon(
                    icon = Icons.Filled.Lock,
                    tint = Red
                )

                Spacer(Modifier.width(12.dp))

                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "قفل برنامه",
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(Modifier.height(4.dp))

                    Text(
                        text = "بازگشت به صفحه ورود رمز",
                        color = Muted,
                        fontSize = 11.sp
                    )
                }

                IconButton(onClick = onLock) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = "قفل برنامه"
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            DeveloperFooter()
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppLogo(size = 38.dp)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = "پولام‌کو",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "نسخه ۱.۰",
                    color = Muted,
                    fontSize = 10.sp
                )
            }
        }
    }

    if (showCategoryManager) {
        CategoryManagerDialog(
            categories = customCategories,
            onSave = onCategoriesChange,
            onDismiss = { showCategoryManager = false }
        )
    }

    if (showRecoveryManager) {
        RecoveryCodeSettingsDialog(onDismiss = { showRecoveryManager = false })
    }

    if (showChangePin) {
        ChangePinDialog(
            onDismiss = { showChangePin = false },
            onSuccess = { showChangePin = false }
        )
    }
}

@Composable
fun SettingsActionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(19.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
            SettingsIcon(icon, tint)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(subtitle, color = Muted, fontSize = 11.sp)
            }
            Icon(Icons.Filled.ChevronLeft, null)
        }
    }
}

@Composable
fun CategoryManagerDialog(
    categories: List<CustomCategory>,
    onSave: (List<CustomCategory>) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var forExpense by remember { mutableStateOf(true) }
    var forIncome by remember { mutableStateOf(false) }
    var icon by remember { mutableStateOf("Category") }
    var error by remember { mutableStateOf("") }
    val icons = listOf("Category", "Restaurant", "ShoppingCart", "DirectionsCar", "Home", "School", "MedicalServices", "SportsEsports", "Work", "Savings", "CardGiftcard", "FitnessCenter")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("مدیریت دسته‌بندی‌ها", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 430.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                OutlinedTextField(name, { name = it; error = "" }, modifier = Modifier.fillMaxWidth(), label = { Text("نام دسته‌بندی") }, singleLine = true)
                Text("این دسته‌بندی در کدام بخش نمایش داده شود؟", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = forExpense, onCheckedChange = { forExpense = it })
                    Text("مخارج")
                    Spacer(Modifier.width(16.dp))
                    Checkbox(checked = forIncome, onCheckedChange = { forIncome = it })
                    Text("درآمد")
                }
                Text("آیکون دسته‌بندی", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                var expanded by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(categoryIcon(icon), null)
                        Spacer(Modifier.width(8.dp))
                        Text(when(icon) { "Restaurant" -> "خوراک"; "ShoppingCart" -> "خرید"; "DirectionsCar" -> "حمل‌ونقل"; "Home" -> "خانه و قبوض"; "School" -> "آموزش"; "MedicalServices" -> "سلامت"; "SportsEsports" -> "تفریح"; "Work" -> "کار"; "Savings" -> "پس‌انداز"; "CardGiftcard" -> "هدیه"; "FitnessCenter" -> "ورزش"; else -> "عمومی" })
                        Spacer(Modifier.weight(1f)); Icon(Icons.Filled.ArrowDropDown, null)
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        icons.forEach { key -> DropdownMenuItem(
                            text = { Row(verticalAlignment = Alignment.CenterVertically) { Icon(categoryIcon(key), null); Spacer(Modifier.width(8.dp)); Text(when (key) { "Restaurant" -> "خوراک"; "ShoppingCart" -> "خرید"; "DirectionsCar" -> "حمل‌ونقل"; "Home" -> "خانه و قبوض"; "School" -> "آموزش"; "MedicalServices" -> "سلامت"; "SportsEsports" -> "تفریح"; "Work" -> "کار"; "Savings" -> "پس‌انداز"; "CardGiftcard" -> "هدیه"; "FitnessCenter" -> "ورزش"; else -> "عمومی" }) } },
                            onClick = { icon = key; expanded = false }
                        ) }
                    }
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                if (categories.isNotEmpty()) {
                    HorizontalDivider()
                    Text("دسته‌بندی‌های ساخته‌شده", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    categories.forEachIndexed { index, item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(categoryIcon(item.icon), null, tint = Green)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.name, fontWeight = FontWeight.Medium)
                                Text(listOfNotNull(if(item.forExpense) "مخارج" else null, if(item.forIncome) "درآمد" else null).joinToString(" و "), color = Muted, fontSize = 10.sp)
                            }
                            IconButton(onClick = { onSave(categories.toMutableList().also { it.removeAt(index) }) }) {
                                Icon(Icons.Filled.DeleteOutline, "حذف", tint = Red)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                when {
                    name.isBlank() -> error = "نام دسته‌بندی را وارد کن"
                    !forExpense && !forIncome -> error = "حداقل یکی از دو بخش را انتخاب کن"
                    (defaultCategories(true) + defaultCategories(false)).any { it.name.equals(name.trim(), true) } -> error = "این نام از قبل در دسته‌بندی‌های پیش‌فرض وجود دارد"
                    categories.any { it.name.equals(name.trim(), true) } -> error = "این دسته‌بندی قبلاً ساخته شده است"
                    else -> { onSave(categories + CustomCategory(name.trim(), forExpense, forIncome, icon)); name = ""; error = "" }
                }
            }) { Text("افزودن دسته‌بندی") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("بستن") } }
    )
}

@Composable
fun RecoveryCodeSettingsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var code by remember { mutableStateOf<String?>(null) }
    var showCode by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (code == null) "ساخت کد بازیابی" else "کد بازیابی جدید", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (code == null) {
                    Text("برای ساخت کد جدید، ابتدا رمز فعلی را وارد کن. کد قبلی پس از ساخت کد جدید باطل می‌شود.", fontSize = 13.sp)
                    PinField(pin, { pin = it; error = "" }, "رمز فعلی", false, {})
                    if (error.isNotBlank()) Text(error, color = Red, fontSize = 12.sp)
                } else {
                    Text("کد بازیابی را در جای امنی ذخیره کن. این کد فقط همین یک‌بار نمایش داده می‌شود.", fontSize = 13.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (showCode) code!! else "••••-••••-••••", modifier = Modifier.weight(1f).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)).padding(14.dp), textAlign = TextAlign.Center, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                        IconButton(onClick = { showCode = !showCode }) { Icon(if (showCode) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = "نمایش یا مخفی‌کردن کد") }
                    }
                    OutlinedButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("PoolamKoo Recovery Code", code.orEmpty()))
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null)
                        Spacer(Modifier.width(7.dp))
                        Text("کپی کد بازیابی")
                    }
                    Text("این کد را در اختیار دیگران قرار نده. در صورت فراموشی رمز ورود، برای بازیابی دسترسی به برنامه به این کد نیاز داری.", color = Red, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            if (code == null) Button(onClick = {
                if (!PinSecurity.verify(context, pin)) error = "رمز فعلی اشتباه است"
                else code = PinSecurity.createRecoveryCode(context)
            }) { Text("تأیید و ساخت کد") }
            else Button(onClick = onDismiss) { Text("کد را ذخیره کردم") }
        },
        dismissButton = { if (code == null) TextButton(onClick = onDismiss) { Text("انصراف") } }
    )
}

@Composable
fun SettingsIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(tint.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint
        )
    }
}

// --------------------------------------------------
// CHANGE PIN
// --------------------------------------------------

@Composable
fun ChangePinDialog(
    onDismiss: () -> Unit,
    onSuccess: () -> Unit
) {

    val context = LocalContext.current

    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }

    var showCurrent by remember { mutableStateOf(false) }
    var showNew by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }

    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = "تغییر رمز ورود",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {

                PinField(
                    value = currentPin,
                    onValueChange = {
                        currentPin = it
                        error = ""
                    },
                    label = "رمز فعلی",
                    visible = showCurrent,
                    onVisibilityChange = {
                        showCurrent = it
                    }
                )

                PinField(
                    value = newPin,
                    onValueChange = {
                        newPin = it
                        error = ""
                    },
                    label = "رمز جدید",
                    visible = showNew,
                    onVisibilityChange = {
                        showNew = it
                    }
                )

                PinField(
                    value = confirmPin,
                    onValueChange = {
                        confirmPin = it
                        error = ""
                    },
                    label = "تکرار رمز جدید",
                    visible = showConfirm,
                    onVisibilityChange = {
                        showConfirm = it
                    }
                )

                if (error.isNotEmpty()) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        !PinSecurity.verify(context, currentPin) -> {
                            error = "رمز فعلی اشتباه است"
                        }

                        newPin.length !in 4..12 -> {
                            error = "رمز جدید باید بین ۴ تا ۱۲ رقم باشد"
                        }

                        newPin != confirmPin -> {
                            error = "تکرار رمز جدید یکسان نیست"
                        }

                        currentPin == newPin -> {
                            error = "رمز جدید باید با رمز فعلی متفاوت باشد"
                        }

                        else -> {
                            PinSecurity.savePin(context, newPin)
                            onSuccess()
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("ذخیره رمز جدید")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("انصراف")
            }
        }
    )
}

// --------------------------------------------------
// PIN FIELD
// --------------------------------------------------

@Composable
fun PinField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    visible: Boolean,
    onVisibilityChange: (Boolean) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = {
            if (
                it.length <= 12 &&
                it.all { c ->
                    c in '0'..'9' ||
                            c in '۰'..'۹' ||
                            c in '٠'..'٩'
                }
            ) {
                onValueChange(it)
            }
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        visualTransformation = if (visible)
            VisualTransformation.None
        else
            PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(
                onClick = { onVisibilityChange(!visible) }
            ) {
                Icon(
                    imageVector = if (visible)
                        Icons.Filled.VisibilityOff
                    else
                        Icons.Filled.Visibility,
                    contentDescription = "نمایش رمز"
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.NumberPassword
        )
    )
}

// --------------------------------------------------
// EMPTY STATE
// --------------------------------------------------

@Composable
fun EmptyState(message: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 35.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {

        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(Green.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.AccountBalanceWallet,
                contentDescription = null,
                tint = Green,
                modifier = Modifier.size(37.dp)
            )
        }

        Spacer(Modifier.height(14.dp))

        Text(
            text = message,
            color = Muted,
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )
    }
}
