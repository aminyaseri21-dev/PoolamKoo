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

fun categoryIconLabel(key: String): String = when (key) {
    "Restaurant" -> "خوراک"
    "ShoppingCart" -> "خرید"
    "DirectionsCar" -> "حمل‌ونقل"
    "Home" -> "خانه و قبوض"
    "School" -> "آموزش"
    "MedicalServices" -> "سلامت"
    "SportsEsports" -> "تفریح"
    "Work" -> "کار"
    "Savings" -> "پس‌انداز"
    "CardGiftcard" -> "هدیه"
    "FitnessCenter" -> "ورزش"
    else -> "عمومی"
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

private val Navy = Color(0xFF203653)
private val NavyLight = Color(0xFF304D70)
private val Green = Color(0xFF159B78)
private val GreenSoft = Color(0xFFE1F4ED)
private val Red = Color(0xFFD65B64)
private val RedSoft = Color(0xFFFBEAEC)
private val BackgroundLight = Color(0xFFF2F5F8)
private val SurfaceLight = Color(0xFFFCFDFE)
private val TextDark = Color(0xFF1D2B3C)
private val Muted = Color(0xFF788696)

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
            background = Color(0xFF101A28),
            surface = Color(0xFF1B293A),
            onBackground = Color(0xFFEAF0F7),
            onSurface = Color(0xFFEAF0F7),
            onSurfaceVariant = Color(0xFFB8C5D3),
            surfaceVariant = Color(0xFF26384B),
            error = Color(0xFFFF8D98)
        )
    } else {
        lightColorScheme(
            primary = Navy,
            secondary = Green,
            background = BackgroundLight,
            surface = SurfaceLight,
            onBackground = TextDark,
            onSurface = TextDark,
            onSurfaceVariant = Color(0xFF586779),
            surfaceVariant = Color(0xFFE8EDF2),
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
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun AmountText(
    amount: Long,
    color: Color = MaterialTheme.colorScheme.onSurface,
    size: androidx.compose.ui.unit.TextUnit = 20.sp
) {
    Text(
        text = "${formatMoney(amount)} تومان",
        color = color,
        fontSize = size,
        fontWeight = FontWeight.Bold
    )
}

// علامت مثبت/منفی قبل از مبلغ و با تأکید بصری بیشتر نمایش داده می‌شود.
@Composable
fun BalanceAmountText(
    amount: Long,
    size: androidx.compose.ui.unit.TextUnit = 20.sp
) {
    val positive = amount >= 0L
    val isDark = MaterialTheme.colorScheme.background == Color(0xFF101A28)
    val amountColor = when {
        positive && isDark -> Color(0xFF8CE2B9)
        !positive && isDark -> Color(0xFFFF9BA5)
        positive -> Color(0xFF16845F)
        else -> Color(0xFFC62838)
    }
    val absoluteAmount = if (amount == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(amount)

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (positive) "+" else "−",
                color = amountColor,
                fontSize = (size.value + 7).sp,
                fontWeight = FontWeight.Black
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = formatMoney(absoluteAmount),
                color = amountColor,
                fontSize = (size.value + 3).sp,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "تومان",
                color = amountColor,
                fontSize = (size.value - 4).sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
fun DeveloperFooter() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "Developed by Amin",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.1.sp,
            textAlign = TextAlign.Center
        )
    }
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
    var revealRecoveryCode by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            elevation = CardDefaults.cardElevation(4.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )

                if (generatedRecovery == null) {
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

                if (error.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp
                    )
                }

                Spacer(Modifier.height(22.dp))

                Button(
                    onClick = {
                        when {
                            pin.length !in 4..12 -> {
                                error = "رمز باید بین ۴ تا ۱۲ رقم باشد"
                            }

                            isSetup && pin != confirmPin -> {
                                error = "رمز و تکرار آن یکسان نیستند"
                            }

                            isSetup -> {
                                PinSecurity.savePin(context, pin)
                                generatedRecovery = PinSecurity.createRecoveryCode(context)
                            }

                            PinSecurity.verify(context, pin) -> {
                                onSuccess()
                            }

                            else -> {
                                error = "رمز واردشده اشتباه است"
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(
                        text = if (isSetup) "ثبت رمز" else "ورود به برنامه",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.height(14.dp))

                if (!isSetup) {
                    TextButton(onClick = { showForgot = true }) {
                        Text("رمز عبور را فراموش کرده‌ام؟", color = MaterialTheme.colorScheme.primary)
                    }
                }

                Text(
                    text = "امنیت اطلاعات مالی تو برای ما مهم است",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
                } else {
                    Spacer(Modifier.height(22.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                Icons.Filled.VerifiedUser,
                                contentDescription = null,
                                tint = Green,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                "کد بازیابی حساب تو",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                "این کد را همین حالا ذخیره کن. اگر رمز ورود را فراموش کنی، فقط با این کد می‌توانی دسترسی را بازیابی کنی. کد را در اختیار دیگران قرار نده.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = if (revealRecoveryCode) generatedRecovery.orEmpty() else "••••-••••-••••",
                                    modifier = Modifier.weight(1f).background(
                                        MaterialTheme.colorScheme.background,
                                        RoundedCornerShape(12.dp)
                                    ).padding(vertical = 15.dp, horizontal = 8.dp),
                                    textAlign = TextAlign.Center,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                IconButton(onClick = { revealRecoveryCode = !revealRecoveryCode }) {
                                    Icon(
                                        if (revealRecoveryCode) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (revealRecoveryCode) "مخفی کردن کد" else "نمایش کد"
                                    )
                                }
                                IconButton(onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("PoolamKoo Recovery Code", generatedRecovery.orEmpty()))
                                }) {
                                    Icon(Icons.Filled.ContentCopy, contentDescription = "کپی کد بازیابی", tint = Green)
                                }
                            }
                            Button(
                                onClick = {
                                    generatedRecovery = null
                                    revealRecoveryCode = false
                                    onSuccess()
                                },
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("کد را ذخیره کردم، ورود به برنامه")
                            }
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            DeveloperFooter()
        }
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
    darkMode: Boolean,
    customCategories: List<CustomCategory>,
    onCategoriesChange: (List<CustomCategory>) -> Unit,
    onDarkModeChange: (Boolean) -> Unit,
    onLock: () -> Unit
) {

    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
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
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Navy)
                    .padding(horizontal = 18.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppLogo(size = 46.dp)

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "پولام‌کو",
                        color = Color.White,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        text = "مدیریت هوشمند پول",
                        color = Color(0xFFD1DCE8),
                        fontSize = 11.sp
                    )
                }

                IconButton(onClick = onLock) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = "قفل برنامه",
                        tint = Color.White
                    )
                }
            }
        },

        bottomBar = {
            Column {
                DeveloperFooter()
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 5.dp
                ) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = {
                        Icon(Icons.Filled.ReceiptLong, null)
                    },
                    label = { Text("مخارج‌ها") }
                )

                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {
                        Icon(Icons.Filled.Payments, null)
                    },
                    label = { Text("درآمدها") }
                )

                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = {
                        Icon(Icons.Filled.BarChart, null)
                    },
                    label = { Text("گزارش‌ها") }
                )

                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = {
                        Icon(Icons.Filled.Settings, null)
                    },
                    label = { Text("تنظیمات") }
                )
                }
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
            0 -> TransactionPage(
                modifier = Modifier.padding(padding),
                transactions = expenses,
                isIncome = false,
                balance = balance,
                onDelete = onDelete
            )

            1 -> TransactionPage(
                modifier = Modifier.padding(padding),
                transactions = incomes,
                isIncome = true,
                balance = balance,
                onDelete = onDelete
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

    if (showAddDialog) {
        AddTransactionDialog(
            isIncome = addIncome,
            customCategories = customCategories,
            onDismiss = { showAddDialog = false },
            onSave = {
                onAdd(it)
                showAddDialog = false
            }
        )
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
    onDelete: (MoneyTransaction) -> Unit
) {

    val grouped = transactions.groupBy { it.date }
    val isDark = MaterialTheme.colorScheme.background == Color(0xFF101A28)
    val summaryBackground = when {
        isIncome && isDark -> Color(0xFF173D32)
        !isIncome && isDark -> Color(0xFF3B252C)
        isIncome -> Color(0xFFE8F6EF)
        else -> Color(0xFFFCECEF)
    }
    val summaryAccent = when {
        isIncome && isDark -> Color(0xFF8CE2B9)
        !isIncome && isDark -> Color(0xFFFF9BA5)
        isIncome -> Color(0xFF08734F)
        else -> Color(0xFFB42332)
    }
    val summaryText = when {
        isIncome && isDark -> Color(0xFFD4F7E5)
        !isIncome && isDark -> Color(0xFFFFDCE0)
        isIncome -> Color(0xFF176447)
        else -> Color(0xFF8F2430)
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
                colors = CardDefaults.cardColors(
                    containerColor = summaryBackground
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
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
                            tint = summaryAccent,
                            modifier = Modifier.size(23.dp)
                        )

                        Spacer(Modifier.width(8.dp))

                        Text(
                            text = if (isIncome)
                                "مجموع درآمدها"
                            else
                                "مجموع مخارج",
                            color = summaryText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    Text(
                        text = "${formatMoney(transactions.sumOf { it.amount })} تومان",
                        color = summaryAccent,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.ExtraBold
                    )

                    Spacer(Modifier.height(15.dp))

                    HorizontalDivider(
                        color = summaryAccent.copy(alpha = if (isDark) 0.34f else 0.25f)
                    )

                    Spacer(Modifier.height(12.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "موجودی کل:",
                            color = summaryText,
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
                    onDelete = { onDelete(transaction) }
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
    onDelete: () -> Unit
) {

    var showDeleteConfirm by remember { mutableStateOf(false) }

    val isDarkTheme = MaterialTheme.colorScheme.background == Color(0xFF101A28)
    val accent = when {
        transaction.isIncome && isDarkTheme -> Color(0xFF72DDB0)
        !transaction.isIncome && isDarkTheme -> Color(0xFFFF8794)
        transaction.isIncome -> Color(0xFF12815F)
        else -> Color(0xFFC43D4B)
    }
    val soft = if (transaction.isIncome) GreenSoft else RedSoft

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(1.dp)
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
                        if (MaterialTheme.colorScheme.background ==
                            Color(0xFFF2F5F8)
                        ) soft
                        else accent.copy(alpha = 0.15f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (transaction.isIncome)
                        Icons.Filled.ArrowDownward
                    else
                        Icons.Filled.ArrowUpward,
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (transaction.description.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = transaction.description,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.End
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (transaction.isIncome) "+" else "−",
                            color = accent,
                            fontWeight = FontWeight.Black,
                            fontSize = 22.sp
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = formatMoney(transaction.amount),
                            color = accent,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp
                        )
                    }
                }
                Text(
                    text = "تومان",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }

            IconButton(
                onClick = { showDeleteConfirm = true }
            ) {
                Icon(
                    Icons.Filled.DeleteOutline,
                    contentDescription = "حذف تراکنش",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
    onDismiss: () -> Unit,
    onSave: (MoneyTransaction) -> Unit
) {

    val context = LocalContext.current

    var title by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var category by remember {
        mutableStateOf(if (isIncome) "حقوق" else "سایر")
    }
    var description by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    var selectedDate by remember {
        mutableStateOf(LocalDate.now().toString())
    }

    var expanded by remember { mutableStateOf(false) }

    val categories = defaultCategories(isIncome) + customCategories.filter {
        if (isIncome) it.forIncome else it.forExpense
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = if (isIncome)
                    "ثبت درآمد جدید"
                else
                    "ثبت هزینه جدید",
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
                Text("ثبت تراکنش")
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
    val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
    val weekEnd = weekStart.plusDays(6)

    // شروع سال شمسی را با تبدیل تاریخ پیدا می‌کنیم تا گزارش سال با تقویم برنامه هماهنگ باشد.
    val jalaliToday = gregorianToJalali(today.year, today.monthValue, today.dayOfMonth)
    val jalaliYearStartGregorianYear = if (jalaliToday.second >= 10) today.year else today.year - 1
    val jalaliYearStart = (jalaliYearStartGregorianYear - 1..jalaliYearStartGregorianYear + 1)
        .flatMap { year -> (19..22).map { day -> LocalDate.of(year, 3, day) } }
        .firstOrNull { date ->
            val j = gregorianToJalali(date.year, date.monthValue, date.dayOfMonth)
            j.second == 1 && j.third == 1
        } ?: LocalDate.of(jalaliYearStartGregorianYear, 3, 21)
    val jalaliYearEnd = jalaliYearStart.plusYears(1).minusDays(1)

    fun expenseInRange(start: LocalDate, end: LocalDate): Long =
        transactions.filter { item ->
            !item.isIncome && runCatching { LocalDate.parse(item.date) }
                .getOrNull()?.let { !it.isBefore(start) && !it.isAfter(end) } == true
        }.sumOf { it.amount }

    val todayExpense = expenseInRange(today, today)
    val weekExpense = expenseInRange(weekStart, weekEnd)
    val yearExpense = expenseInRange(jalaliYearStart, jalaliYearEnd)

    val monthPrefix = today.format(
        DateTimeFormatter.ofPattern("yyyy-MM")
    )

    val monthTransactions = transactions.filter {
        it.date.startsWith(monthPrefix)
    }

    val monthIncome = monthTransactions
        .filter { it.isIncome }
        .sumOf { it.amount }

    val monthExpense = monthTransactions
        .filter { !it.isIncome }
        .sumOf { it.amount }

    val topExpenses = transactions
        .filter { !it.isIncome }
        .groupBy { it.category }
        .mapValues { entry ->
            entry.value.sumOf { it.amount }
        }
        .toList()
        .sortedByDescending { it.second }
        .take(5)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(
            top = 18.dp,
            bottom = 30.dp
        ),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {

        item {
            SectionTitle(
                title = "گزارش‌های مالی",
                subtitle = "خلاصه وضعیت مالی و عملکرد هزینه‌ها"
            )
        }

        item {
            ReportCard(
                title = "مجموع درآمدها",
                amount = income,
                color = Green,
                icon = Icons.Filled.TrendingUp
            )
        }

        item {
            ReportCard(
                title = "مجموع مخارج",
                amount = expense,
                color = Red,
                icon = Icons.Filled.TrendingDown
            )
        }

        item {
            ReportCard(
                title = "موجودی کل",
                amount = income - expense,
                color = if (income - expense >= 0) Green else Red,
                icon = Icons.Filled.AccountBalanceWallet,
                signedBalance = true
            )
        }

        item {
            Spacer(Modifier.height(5.dp))
            SectionTitle(
                title = "گزارش مخارج دوره‌ای",
                subtitle = "هزینه‌های امروز، هفته و سال جاری"
            )
        }

        item {
            ReportCard(
                title = "مخارج امروز",
                amount = todayExpense,
                color = Red,
                icon = Icons.Filled.Today
            )
        }

        item {
            ReportCard(
                title = "مخارج این هفته",
                amount = weekExpense,
                color = Red,
                icon = Icons.Filled.DateRange
            )
        }

        item {
            ReportCard(
                title = "مخارج امسال",
                amount = yearExpense,
                color = Red,
                icon = Icons.Filled.CalendarMonth
            )
        }

        item {
            Spacer(Modifier.height(5.dp))
            SectionTitle(
                title = "گزارش این ماه",
                subtitle = "عملکرد مالی ماه جاری"
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SmallReportCard(
                    title = "درآمد ماه",
                    amount = monthIncome,
                    color = Green,
                    modifier = Modifier.weight(1f)
                )

                SmallReportCard(
                    title = "مخارج ماه",
                    amount = monthExpense,
                    color = Red,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Spacer(Modifier.height(5.dp))
            SectionTitle(
                title = "بیشترین مخارج",
                subtitle = "پنج دسته‌بندی با بیشترین هزینه"
            )
        }

        if (topExpenses.isEmpty()) {
            item {
                EmptyState("هنوز هزینه‌ای برای گزارش وجود ندارد")
            }
        }

        items(topExpenses) { entry ->
            val category = entry.first
            val amount = entry.second

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(RedSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.Category,
                            null,
                            tint = Red
                        )
                    }

                    Spacer(Modifier.width(10.dp))

                    Text(
                        text = category,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )

                    Text(
                        text = "${formatMoney(amount)} تومان",
                        fontWeight = FontWeight.Bold,
                        color = Red,
                        fontSize = 13.sp
                    )
                }
            }
        }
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                containerColor = MaterialTheme.colorScheme.surface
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                containerColor = MaterialTheme.colorScheme.surface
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                containerColor = MaterialTheme.colorScheme.surface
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

        DeveloperFooter()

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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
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
                            text = { Row(verticalAlignment = Alignment.CenterVertically) { Icon(categoryIcon(key), null); Spacer(Modifier.width(8.dp)); Text(categoryIconLabel(key)) } },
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
                                Text(listOfNotNull(if(item.forExpense) "مخارج" else null, if(item.forIncome) "درآمد" else null).joinToString(" و "), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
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
                    Text(code!!, modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)).padding(14.dp), textAlign = TextAlign.Center, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )
    }
}
