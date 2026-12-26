
package com.poolamkoo.app

import android.app.DatePickerDialog
import android.os.Bundle
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

// ---------------- DATABASE ----------------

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

// ---------------- NUMBER FORMAT ----------------

fun persianNumber(value: String): String {

    val english = "0123456789"
    val persian = "۰۱۲۳۴۵۶۷۸۹"

    return value.map {
        val index = english.indexOf(it)

        if (index >= 0) {
            persian[index]
        } else {
            it
        }
    }.joinToString("")
}

fun formatMoney(value: Long): String {
    return persianNumber(
        String.format(Locale.US, "%,d", value)
    )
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

// ---------------- GREGORIAN TO JALALI ----------------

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

// ---------------- PIN SECURITY ----------------

object PinSecurity {

    private const val PREFS = "poolamkoo_security"
    private const val SALT = "pin_salt"
    private const val HASH = "pin_hash"

    private fun normalize(pin: String): String {
        return normalizeDigits(pin)
    }

    private fun hash(
        pin: String,
        salt: ByteArray
    ): ByteArray {

        val spec = PBEKeySpec(
            normalize(pin).toCharArray(),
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

    fun savePin(
        context: Context,
        pin: String
    ) {

        val salt = ByteArray(16)

        SecureRandom().nextBytes(salt)

        val hashed = hash(pin, salt)

        context.getSharedPreferences(
            PREFS,
            Context.MODE_PRIVATE
        ).edit()
            .putString(
                SALT,
                android.util.Base64.encodeToString(salt, 0)
            )
            .putString(
                HASH,
                android.util.Base64.encodeToString(hashed, 0)
            )
            .apply()
    }

    fun verify(
        context: Context,
        pin: String
    ): Boolean {

        val prefs = context.getSharedPreferences(
            PREFS,
            Context.MODE_PRIVATE
        )

        val saltText = prefs.getString(SALT, null)
            ?: return false

        val hashText = prefs.getString(HASH, null)
            ?: return false

        return try {

            val salt = android.util.Base64.decode(
                saltText,
                0
            )

            val savedHash = android.util.Base64.decode(
                hashText,
                0
            )

            val enteredHash = hash(pin, salt)

            java.security.MessageDigest.isEqual(
                savedHash,
                enteredHash
            )

        } catch (_: Exception) {
            false
        }
    }
}

// ---------------- ACTIVITY ----------------

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            PoolamKooApp()
        }
    }
}

// ---------------- COLORS ----------------

private val Navy = Color(0xFF172D4B)
private val Green = Color(0xFF20B98A)
private val BackgroundLight = Color(0xFFF3F6F8)
private val SurfaceLight = Color(0xFFFFFFFF)
private val TextDark = Color(0xFF192B40)
private val Red = Color(0xFFE45D65)

// ---------------- APP ----------------

@Composable
fun PoolamKooApp() {

    val context = LocalContext.current

    val database = remember {
        AppDatabase.get(context)
    }

    val dao = database.transactionDao()

    val scope = rememberCoroutineScope()

    val transactions by dao.getAll()
        .collectAsState(initial = emptyList())

    // صفحه قفل در اولین اجرای برنامه نیز نمایش داده می‌شود.
    var unlocked by remember {
        mutableStateOf(false)
    }

    var showPinSetup by remember {
        mutableStateOf(!PinSecurity.hasPin(context))
    }

    var darkMode by remember {
        mutableStateOf(false)
    }

    MaterialTheme(
        colorScheme = if (darkMode) {

            darkColorScheme(
                primary = Green,
                background = Color(0xFF101C2B),
                surface = Color(0xFF1B2A3C)
            )

        } else {

            lightColorScheme(
                primary = Navy,
                secondary = Green,
                background = BackgroundLight,
                surface = SurfaceLight
            )
        }
    ) {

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
                    scope.launch {
                        dao.insert(item)
                    }
                },

                onDelete = { item ->
                    scope.launch {
                        dao.delete(item)
                    }
                },

                darkMode = darkMode,

                onDarkModeChange = {
                    darkMode = it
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

// ---------------- PIN SCREEN ----------------

@Composable
fun PinScreen(
    isSetup: Boolean,
    onSuccess: () -> Unit
) {

    val context = LocalContext.current

    var pin by remember {
        mutableStateOf("")
    }

    var confirmPin by remember {
        mutableStateOf("")
    }

    var error by remember {
        mutableStateOf("")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundLight)
            .padding(28.dp),

        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {

        Text(
            "پولام‌کو",
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            color = Navy
        )

        Spacer(Modifier.height(10.dp))

        Text(
            if (isSetup)
                "برای برنامه رمز تعیین کن"
            else
                "برای ورود رمز خود را وارد کن",

            color = TextDark,
            fontSize = 16.sp
        )

        Spacer(Modifier.height(30.dp))

        OutlinedTextField(
            value = pin,

            onValueChange = {
                if (
                    it.length <= 12 &&
                    it.all { c -> c in '0'..'9' || c in '۰'..'۹' || c in '٠'..'٩' }
                ) {
                    pin = it
                    error = ""
                }
            },

            label = {
                Text("رمز عددی")
            },

            visualTransformation =
                PasswordVisualTransformation(),

            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.NumberPassword
            ),

            singleLine = true
        )

        if (isSetup) {

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = confirmPin,

                onValueChange = {
                    if (
                        it.length <= 12 &&
                        it.all { c -> c in '0'..'9' || c in '۰'..'۹' || c in '٠'..'٩' }
                    ) {
                        confirmPin = it
                        error = ""
                    }
                },

                label = {
                    Text("تکرار رمز")
                },

                visualTransformation =
                    PasswordVisualTransformation(),

                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword
                ),

                singleLine = true
            )
        }

        Spacer(Modifier.height(12.dp))

        if (error.isNotEmpty()) {
            Text(
                error,
                color = Red
            )
        }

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
                        onSuccess()
                    }

                    PinSecurity.verify(context, pin) -> {
                        onSuccess()
                    }

                    else -> {
                        error = "رمز اشتباه است"
                    }
                }
            },

            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),

            colors = ButtonDefaults.buttonColors(
                containerColor = Navy
            )
        ) {

            Text(
                if (isSetup)
                    "ثبت رمز"
                else
                    "ورود به برنامه"
            )
        }

        Spacer(Modifier.height(12.dp))

        Text(
            "رمز شما به‌صورت هش‌شده ذخیره می‌شود.",
            fontSize = 12.sp,
            color = Color.Gray
        )
    }
}

// ---------------- MAIN SCREEN ----------------

@Composable
fun MainScreen(
    transactions: List<MoneyTransaction>,
    onAdd: (MoneyTransaction) -> Unit,
    onDelete: (MoneyTransaction) -> Unit,
    darkMode: Boolean,
    onDarkModeChange: (Boolean) -> Unit,
    onLock: () -> Unit
) {

    var selectedTab by remember {
        mutableIntStateOf(0)
    }

    var showAddDialog by remember {
        mutableStateOf(false)
    }

    var addIncome by remember {
        mutableStateOf(false)
    }

    val expenses = transactions.filter {
        !it.isIncome
    }

    val incomes = transactions.filter {
        it.isIncome
    }

    val totalIncome = incomes.sumOf {
        it.amount
    }

    val totalExpense = expenses.sumOf {
        it.amount
    }

    val balance = totalIncome - totalExpense

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,

        topBar = {

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Navy)
                    .padding(
                        horizontal = 20.dp,
                        vertical = 18.dp
                    ),

                horizontalArrangement =
                    Arrangement.SpaceBetween,

                verticalAlignment =
                    Alignment.CenterVertically
            ) {

                Column {

                    Text(
                        "پولام‌کو",
                        color = Color.White,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        "مدیریت هوشمند پول",
                        color = Color.LightGray,
                        fontSize = 12.sp
                    )
                }

                IconButton(
                    onClick = onLock
                ) {

                    Icon(
                        Icons.Default.Lock,
                        contentDescription = "قفل",
                        tint = Color.White
                    )
                }
            }
        },

        bottomBar = {

            NavigationBar(
                containerColor =
                    MaterialTheme.colorScheme.surface
            ) {

                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = {
                        selectedTab = 0
                    },
                    icon = {
                        Icon(Icons.Default.ReceiptLong, null)
                    },
                    label = {
                        Text("مخارج‌ها")
                    }
                )

                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                    },
                    icon = {
                        Icon(Icons.Default.Payments, null)
                    },
                    label = {
                        Text("درآمدها")
                    }
                )

                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = {
                        selectedTab = 2
                    },
                    icon = {
                        Icon(Icons.Default.BarChart, null)
                    },
                    label = {
                        Text("گزارش‌ها")
                    }
                )

                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = {
                        selectedTab = 3
                    },
                    icon = {
                        Icon(Icons.Default.Settings, null)
                    },
                    label = {
                        Text("تنظیمات")
                    }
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
                    contentColor = Color.White
                ) {

                    Icon(
                        Icons.Default.Add,
                        contentDescription = "افزودن"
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
                onDarkModeChange = onDarkModeChange,
                onLock = onLock
            )
        }
    }

    if (showAddDialog) {

        AddTransactionDialog(
            isIncome = addIncome,

            onDismiss = {
                showAddDialog = false
            },

            onSave = {
                onAdd(it)
                showAddDialog = false
            }
        )
    }
}

// ---------------- TRANSACTION PAGE ----------------

@Composable
fun TransactionPage(
    modifier: Modifier = Modifier,
    transactions: List<MoneyTransaction>,
    isIncome: Boolean,
    balance: Long,
    onDelete: (MoneyTransaction) -> Unit
) {

    val grouped = transactions.groupBy {
        it.date
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),

        contentPadding = PaddingValues(
            top = 16.dp,
            bottom = 90.dp
        ),

        verticalArrangement =
            Arrangement.spacedBy(12.dp)
    ) {

        item {

            Card(
                modifier = Modifier.fillMaxWidth(),

                shape = RoundedCornerShape(22.dp),

                colors = CardDefaults.cardColors(
                    containerColor = Navy
                )
            ) {

                Column(
                    Modifier.padding(22.dp)
                ) {

                    Text(
                        if (isIncome)
                            "مجموع درآمدها"
                        else
                            "مجموع مخارج",

                        color = Color.LightGray
                    )

                    Spacer(Modifier.height(8.dp))

                    Text(
                        "${formatMoney(transactions.sumOf { it.amount })} تومان",

                        color = Color.White,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(Modifier.height(12.dp))

                    Text(
                        "موجودی کل: ${formatMoney(balance)} تومان",

                        color = Color(0xFFBCEEDC),
                        fontSize = 13.sp
                    )
                }
            }
        }

        item {

            Text(
                if (isIncome)
                    "فهرست درآمدها"
                else
                    "فهرست مخارج",

                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        if (transactions.isEmpty()) {

            item {

                EmptyState(
                    if (isIncome)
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

                Text(
                    persianDate(date),

                    modifier = Modifier.padding(top = 8.dp),

                    color = Green,
                    fontWeight = FontWeight.Bold
                )
            }

            items(
                dayTransactions,
                key = { it.id }
            ) { transaction ->

                Card(
                    modifier = Modifier.fillMaxWidth(),

                    shape = RoundedCornerShape(16.dp),

                    colors = CardDefaults.cardColors(
                        containerColor =
                            MaterialTheme.colorScheme.surface
                    )
                ) {

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),

                        verticalAlignment =
                            Alignment.CenterVertically
                    ) {

                        Column(
                            Modifier.weight(1f)
                        ) {

                            Text(
                                transaction.title,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )

                            Text(
                                transaction.category,
                                fontSize = 12.sp,
                                color = Color.Gray
                            )
                        }

                        Column(
                            horizontalAlignment =
                                Alignment.End
                        ) {

                            Text(
                                "${formatMoney(transaction.amount)} تومان",

                                color = if (isIncome) Green else Red,
                                fontWeight = FontWeight.Bold
                            )

                            IconButton(
                                onClick = {
                                    onDelete(transaction)
                                }
                            ) {

                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = "حذف",
                                    tint = Color.Gray
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------- ADD TRANSACTION ----------------

@Composable
fun AddTransactionDialog(
    isIncome: Boolean,
    onDismiss: () -> Unit,
    onSave: (MoneyTransaction) -> Unit
) {

    val context = LocalContext.current

    var title by remember {
        mutableStateOf("")
    }

    var amount by remember {
        mutableStateOf("")
    }

    var category by remember {
        mutableStateOf(
            if (isIncome) "حقوق" else "سایر"
        )
    }

    var description by remember {
        mutableStateOf("")
    }

    var error by remember {
        mutableStateOf("")
    }

    var selectedDate by remember {
        mutableStateOf(LocalDate.now().toString())
    }

    val categories = if (isIncome) {

        listOf(
            "حقوق",
            "فروش",
            "هدیه",
            "سرمایه‌گذاری",
            "سایر"
        )

    } else {

        listOf(
            "خوراک",
            "حمل‌ونقل",
            "خرید",
            "قبوض",
            "سلامت",
            "تفریح",
            "سایر"
        )
    }

    AlertDialog(

        onDismissRequest = onDismiss,

        title = {
            Text(
                if (isIncome)
                    "ثبت درآمد جدید"
                else
                    "ثبت هزینه جدید",

                fontWeight = FontWeight.Bold
            )
        },

        text = {

            Column(
                verticalArrangement =
                    Arrangement.spacedBy(10.dp)
            ) {

                OutlinedTextField(
                    value = title,
                    onValueChange = {
                        title = it
                    },
                    label = {
                        Text("عنوان")
                    },
                    singleLine = true
                )

                OutlinedTextField(
                    value = amount,

                    onValueChange = {
                        if (
                            it.all { c ->
                                c in '0'..'9' ||
                                c in '۰'..'۹' ||
                                c in '٠'..'٩'
                            }
                        ) {
                            amount = it
                        }
                    },

                    label = {
                        Text("مبلغ به تومان")
                    },

                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number
                    ),

                    singleLine = true
                )

                Text(
                    "دسته‌بندی",
                    fontSize = 13.sp
                )

                var expanded by remember {
                    mutableStateOf(false)
                }

                Box {

                    OutlinedButton(
                        onClick = {
                            expanded = true
                        }
                    ) {

                        Text(category)

                        Icon(
                            Icons.Default.ArrowDropDown,
                            null
                        )
                    }

                    DropdownMenu(
                        expanded = expanded,

                        onDismissRequest = {
                            expanded = false
                        }
                    ) {

                        categories.forEach {

                            DropdownMenuItem(
                                text = {
                                    Text(it)
                                },

                                onClick = {
                                    category = it
                                    expanded = false
                                }
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = {

                        val today = LocalDate.parse(
                            selectedDate
                        )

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

                    modifier = Modifier.fillMaxWidth()
                ) {

                    Icon(
                        Icons.Default.CalendarMonth,
                        null
                    )

                    Spacer(Modifier.width(8.dp))

                    Text(
                        "تاریخ: ${persianDate(selectedDate)}"
                    )
                }

                OutlinedTextField(
                    value = description,

                    onValueChange = {
                        description = it
                    },

                    label = {
                        Text("توضیحات (اختیاری)")
                    },

                    minLines = 2
                )

                if (error.isNotEmpty()) {

                    Text(
                        error,
                        color = Red
                    )
                }
            }
        },

        confirmButton = {

            Button(
                onClick = {

                    val normalizedAmount = normalizeDigits(
                        amount
                    ).toLongOrNull()

                    when {

                        title.isBlank() -> {
                            error = "عنوان را وارد کن"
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
                }
            ) {

                Text("ثبت")
            }
        },

        dismissButton = {

            TextButton(
                onClick = onDismiss
            ) {

                Text("انصراف")
            }
        }
    )
}

// ---------------- REPORTS ----------------

@Composable
fun ReportPage(
    modifier: Modifier = Modifier,
    income: Long,
    expense: Long,
    transactions: List<MoneyTransaction>
) {

    val today = LocalDate.now()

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
            .padding(16.dp),

        verticalArrangement =
            Arrangement.spacedBy(14.dp),

        contentPadding =
            PaddingValues(bottom = 30.dp)
    ) {

        item {

            Text(
                "گزارش‌های مالی",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            ReportCard(
                "مجموع درآمدها",
                income,
                Green
            )
        }

        item {
            ReportCard(
                "مجموع مخارج",
                expense,
                Red
            )
        }

        item {
            ReportCard(
                "موجودی کل",
                income - expense,
                Navy
            )
        }

        item {

            Text(
                "گزارش این ماه",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            ReportCard(
                "درآمد ماه",
                monthIncome,
                Green
            )
        }

        item {
            ReportCard(
                "مخارج ماه",
                monthExpense,
                Red
            )
        }

        item {

            Text(
                "بیشترین مخارج بر اساس دسته‌بندی",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (topExpenses.isEmpty()) {

            item {
                EmptyState(
                    "هنوز هزینه‌ای برای گزارش وجود ندارد"
                )
            }
        }

        items(topExpenses) { entry ->

            val category = entry.first
            val amount = entry.second

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {

                Row(
                    modifier = Modifier.padding(16.dp),

                    horizontalArrangement =
                        Arrangement.SpaceBetween
                ) {

                    Text(category)

                    Spacer(
                        Modifier.weight(1f)
                    )

                    Text(
                        "${formatMoney(amount)} تومان",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

// ---------------- REPORT CARD ----------------

@Composable
fun ReportCard(
    title: String,
    amount: Long,
    color: Color
) {

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp)
    ) {

        Column(
            Modifier.padding(18.dp)
        ) {

            Text(
                title,
                color = Color.Gray
            )

            Spacer(Modifier.height(7.dp))

            Text(
                "${formatMoney(amount)} تومان",

                color = color,
                fontWeight = FontWeight.Bold,
                fontSize = 21.sp
            )
        }
    }
}

// ---------------- SETTINGS ----------------

@Composable
fun SettingsPage(
    modifier: Modifier = Modifier,
    darkMode: Boolean,
    onDarkModeChange: (Boolean) -> Unit,
    onLock: () -> Unit
) {

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(20.dp),

        verticalArrangement =
            Arrangement.spacedBy(18.dp)
    ) {

        Text(
            "تنظیمات",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp)
        ) {

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),

                verticalAlignment =
                    Alignment.CenterVertically
            ) {

                Column(
                    Modifier.weight(1f)
                ) {

                    Text(
                        "حالت تاریک",
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        "تغییر ظاهر برنامه",
                        color = Color.Gray,
                        fontSize = 12.sp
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
            shape = RoundedCornerShape(18.dp)
        ) {

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),

                verticalAlignment =
                    Alignment.CenterVertically
            ) {

                Column(
                    Modifier.weight(1f)
                ) {

                    Text(
                        "قفل برنامه",
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        "قفل کردن صفحه برنامه",
                        color = Color.Gray,
                        fontSize = 12.sp
                    )
                }

                IconButton(
                    onClick = onLock
                ) {

                    Icon(
                        Icons.Default.Lock,
                        contentDescription = "قفل برنامه"
                    )
                }
            }
        }

        Text(
            "پولام‌کو نسخه ۱.۰",
            color = Color.Gray,
            fontSize = 12.sp
        )
    }
}

// ---------------- EMPTY STATE ----------------

@Composable
fun EmptyState(message: String) {

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(30.dp),

        horizontalAlignment =
            Alignment.CenterHorizontally
    ) {

        Icon(
            Icons.Default.AccountBalanceWallet,

            contentDescription = null,

            tint = Green,

            modifier = Modifier.size(48.dp)
        )

        Spacer(Modifier.height(12.dp))

        Text(
            message,
            color = Color.Gray
        )
    }
}
