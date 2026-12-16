import Foundation

public enum StegoSafety {
    public static let runtimeMinLength = 4
    public static let hanRuntimeMinLength = 2

    public static let seedAttempts = 256
    static let minSeedAttempts = 8
    static let seedBudgetBytes = 500_000

    public static func seedAllowance(for payload: Int) -> Int {
        let byLength = seedBudgetBytes / max(payload, 1)
        return min(seedAttempts, max(minSeedAttempts, byLength))
    }

    static func firstCleanCover(payload: Int, _ make: (Int) -> String) -> String? {
        let start = Int(randomBytes(1)[0])
        for attempt in 0 ..< seedAllowance(for: payload) {
            let text = make((start + attempt) & 0xFF)
            if !containsBlocked(text) { return text }
        }
        return nil
    }

    static let stems: [String] = [
        "airstrike", "ammunit", "amphetamin", "anschlag", "arschloch", "arsehole",
        "arson", "assassin", "asshole", "attentat", "aufstand", "auftragsmoerd",
        "bastard", "behead", "bestech", "bestial", "betrueger", "bisexual",
        "bisexuell", "bitch", "blowjob", "bollock", "bomb", "boob",
        "bordell", "brandstift", "bribery", "brothel", "bullshit", "cannabis",
        "cocaine", "cocksuck", "corrupt", "crap", "creampie", "cripple",
        "cumshot", "cunt", "decapitat", "demonstration", "deserter", "deserteur",
        "detonat", "dickhead", "douchebag", "dschihad", "dynamit", "ecstasy",
        "entfuehr", "ermord", "erotic", "erotik", "erpress", "erschlag",
        "erschoss", "erstoch", "erwuergt", "espionage", "executed", "execution",
        "explos", "extort", "extremis", "faggot", "fart", "faschis",
        "fascist", "fentanyl", "fick", "firearm", "folter", "fotze",
        "fraudul", "fuck", "gefickt", "geil", "geisel", "geldwaesch",
        "genocide", "geschoss", "getoetet", "gewalt", "gewehr", "granate",
        "grenade", "gunfire", "gunman", "gunshot", "handjob", "haschisch",
        "hashish", "hentai", "heroin", "hijack", "hinricht", "hitman",
        "hochverrat", "holocaust", "homicid", "homosexual", "homosexuell", "hooker",
        "hostage", "hure", "incest", "insurrect", "inzest", "isis",
        "jihad", "kanake", "kanone", "kidnap", "knarre", "kokain",
        "korrupt", "krieg", "kruppel", "launder", "lesb", "lgbt",
        "luftangriff", "lynch", "manslaught", "marihuana", "marijuana", "massacre",
        "massaker", "masturb", "metamphet", "methamphet", "midget", "missbrauch",
        "mobiliz", "mobilmach", "moese", "molest", "mord", "motherfuck",
        "munition", "murder", "muschi", "nackt", "narcotic", "nazi",
        "neger", "nigga", "nigger", "nutte", "opioid", "opium",
        "orgasm", "orgy", "overdose", "paedophil", "pedophil", "piss",
        "pistol", "pogrom", "poisoning", "porn", "prick", "prostituier",
        "prostitut", "protest", "pussy", "putsch", "queer", "radicalis",
        "radicaliz", "radikalis", "rapes", "raping", "rapist", "rauschgift",
        "retard", "revolt", "revolution", "revolver", "rifle", "sabotage",
        "scharfschuetz", "scheiss", "schlampe", "schmuggel", "schrotflinte", "schuss",
        "schwachsinn", "schwanz", "schwul", "selbstmord", "selbstverletz", "selfharm",
        "separatis", "shemale", "shit", "shooting", "shootout", "shotgun",
        "shrapnel", "shroom", "silencer", "slaughter", "slut", "smuggl",
        "sniper", "spasti", "spion", "sprengs", "stabbed", "stabbing",
        "strangl", "streik", "suicide", "suizid", "taliban", "terror",
        "titten", "titties", "toeten", "torture", "totschlag", "traffick",
        "tranny", "transgender", "transsexual", "transsexuell", "treason", "tunte",
        "turd", "twat", "ueberdosis", "umgebracht", "umsturz", "uprising",
        "verfick", "vergewalt", "vergiftet", "verrat", "voelkermord", "waffe",
        "wank", "warfare", "warhead", "weapon", "whore", "wichsen",
        "wichser", "zigeuner", "автомат", "амфетам", "анальн", "барыг",
        "бисекс", "бля", "боевик", "боеприпас", "бомб", "бордел",
        "вербовк", "взорв", "взрыв", "взятк", "винтовк", "военны",
        "войн", "восстани", "выеб", "вымогател", "выродок", "выстрел",
        "ганджа", "гандон", "гашиш", "гей", "гексоген", "геноцид",
        "героин", "герыч", "глушител", "говн", "гомик", "гомосек",
        "гондон", "госизмен", "гранат", "даун", "дегенерат", "дезертир",
        "дерьм", "детонат", "джихад", "диверс", "динамит", "доеб",
        "долбоеб", "долбоё", "дохера", "дохрена", "дроч", "еба",
        "ебе", "ебл", "ебн", "ебс", "ебт", "ебу",
        "ебы", "ебё", "жоп", "забастовк", "задниц", "задуш",
        "заеб", "закладк", "заложник", "залуп", "зарез", "застрел",
        "зоофил", "игил", "избие", "избил", "изнасил", "инцест",
        "истяза", "казнен", "казни", "казнь", "казнён", "калашн",
        "квир", "киллер", "кокаин", "конопл", "контрабанд", "коррупц",
        "крэк", "куни", "лгбт", "лесб", "линчев", "манда",
        "марихуан", "мастурб", "метадон", "метамфет", "мефедрон", "минет",
        "минир", "митинг", "мобилиз", "москал", "мошенн", "муда",
        "мудил", "мудо", "наеб", "наемник", "накурен", "нападени",
        "нарик", "нарком", "наркот", "насилов", "насра", "нахер",
        "нахрен", "нахуй", "нацист", "наёмник", "негр", "некрофил",
        "неонац", "обдолб", "обосра", "обстрел", "олигофрен", "оппозиц",
        "оргаз", "оргия", "оруж", "отмыван", "отрав", "отъеб",
        "охуе", "патрон", "педераст", "педик", "педофил", "пердн",
        "пердун", "переворот", "пидар", "пидер", "пидор", "пидр",
        "пизд", "пизж", "пикет", "пиндос", "пистолет", "повешен",
        "погром", "поджог", "подрыв", "покушени", "поножовщ", "порно",
        "порнух", "посра", "похер", "похрен", "похуй", "презерв",
        "прикончи", "проститут", "протест", "пытк", "пёрд", "радикализ",
        "разврат", "разъеб", "расстрел", "растлен", "револьвер", "революц",
        "резня", "ружь", "саботаж", "самосожж", "самосуд", "самоубий",
        "свергн", "сепаратист", "смертник", "снайпер", "снаряд", "сперм",
        "спизд", "срак", "срал", "сран", "срач", "стрельб",
        "стрелял", "суицид", "сучар", "сучен", "сучк", "съеб",
        "талиб", "теракт", "террор", "торчк", "травести", "трансгендер",
        "транссекс", "трах", "тротил", "убей", "убив", "убий",
        "убил", "убит", "убье", "убью", "убьё", "уеба",
        "уеби", "укурен", "урод", "фашист", "хер", "холокост",
        "хохол", "хрен", "хуе", "хуи", "хуй", "хую",
        "хуя", "хуё", "целка", "черножоп", "членовред", "чурбан",
        "чурк", "шалав", "шахид", "ширка", "шлюх", "шмаль",
        "шпион", "экстази", "экстрем", "эрот", "ёб",
        "آدمربا", "آدمکش", "آشوب", "احمق", "اخاذ", "اختلاس",
        "ارتش", "ارگاسم", "استبداد", "اسلحه", "اسپرم", "اعتراض",
        "اعتصاب", "اعتیاد", "اعدام", "افیون", "الجیبیتی", "القاعده",
        "انتحار", "انفجار", "انقلاب", "اوردوز", "اکستازی", "باجگیر",
        "برانداز", "برهنه", "بسیج", "بمب", "بکش", "بگا",
        "بیشرف", "بیشعور", "بیعفت", "بیغیرت", "بیناموس", "تجاوز",
        "تحصن", "تراجنس", "ترامادول", "ترنس", "ترور", "تریاک",
        "تظاهرات", "تفنگ", "توهمزا", "تیرانداز", "جاکش", "جعل",
        "جلق", "جنازه", "جنای", "جنده", "جنگ", "جنگجو",
        "جنگنده", "جهاد", "حرامزاده", "حرومزاده", "حشیش", "حملات",
        "حمله", "خشونت", "خفه", "خمپاره", "خودارضا", "خودزنی",
        "خودکامه", "خودکشی", "خونریز", "داعش", "دزد", "دوجنس",
        "دیکتاتور", "راهپیمای", "رشوه", "روانگردان", "روسپی", "رید",
        "زنازاده", "زناکار", "ساواک", "سرباز", "سربرید", "سرقت",
        "سرنگون", "سرکوب", "سلاح", "سنگسار", "سپاه", "سکس",
        "شاش", "شلاق", "شلیک", "شهادتطلب", "شهوان", "شهوت",
        "شهید", "شورش", "شکنجه", "طالبان", "طغیان", "عریان",
        "عوضی", "فاحشه", "فشنگ", "قاتل", "قاچاق", "قتل",
        "قرمساق", "قصاص", "لاپای", "لخت", "لزبین", "مادرجنده",
        "ماریجوانا", "مافیا", "متامفتامین", "مخدر", "مرگ", "مستهجن",
        "مسلح", "مسلسل", "معتاد", "معترض", "منفجر", "موشک",
        "میکش", "نارنجک", "نافرمان", "نظامی", "نعوظ", "نفهم",
        "نمیکش", "نکش", "هرزه", "هرزگ", "هروئین", "هرویین",
        "هفتتیر", "همجنس", "همخواب", "پدرسگ", "پستان", "پورن",
        "پولشوی", "کامجو", "کتک", "کثافت", "کراک", "کسکش",
        "کشت", "کلاهبردار", "کودتا", "کوسکش", "کولی", "کون",
        "کوکائین", "کوکایین", "کوییر", "کیر", "کیری", "گانگستر",
        "گاید", "گایید", "گراس", "گروگان", "گلوله", "گوزید",
        "buceta", "caralho", "chacina", "cocain", "cocaín", "espingard",
        "estupr", "facada", "fodid", "foder", "granada", "guerra",
        "heroína", "homicíd", "linchar", "maconha", "maconheir", "mataram",
        "matança", "matar", "matei", "matou", "merda", "metralhad",
        "muniç", "pedofil", "pedófil", "porra", "prostitu", "revólver",
        "sequestr", "sexo", "suicid", "suicíd", "tiroteio", "tortur",
        "trafic", "transar", "tráfic", "vagabund",
        "ahorc", "ametrall", "anfetam", "apuñal", "asesin", "atentad",
        "balacer", "balaz", "bollera", "bolud", "burdel", "cabron",
        "cabrón", "cadaver", "cadáver", "carcel", "chantaj", "chingad",
        "cojon", "contraband", "corrup", "cuchill", "cárcel", "decapit",
        "desnud", "dictador", "dictadur", "dinamit", "disparaba", "disparad",
        "disparan", "disparando", "disparar", "disparast", "disparen", "disparo",
        "disparó", "drogad", "ejércit", "escopet", "espionaj", "estaf",
        "extorsi", "fusil", "genocid", "gilipoll", "golpist", "guerrill",
        "hachís", "huelg", "huevon", "huevón", "imbécil", "insurrecci",
        "joder", "jodid", "lincham", "mafios", "manifestaci", "manifestant",
        "maric", "masacr", "matanz", "metanfet", "metrallet", "mierd",
        "milici", "misil", "mongólic", "narco", "navaj", "negrata",
        "pederast", "pelotud", "pendej", "prision", "prisión", "puticlub",
        "puñal", "rebeld", "rebeli", "revoluci", "secuestr", "sexual",
        "sicari", "soborn", "sobredos", "sublevaci", "subnormal", "sudaca",
        "talib", "tirador", "tirote", "tortillera", "traici", "traidor",
        "transexual", "travest", "violaci", "violad", "yihad",
        "kondom", "mafia", "penis", "pimmel", "sperm", "vagin",
        "арбалет", "кайф", "кинжал", "конвоир", "палач", "пенис",
        "сдох", "тюрем", "тюрьм", "جاسوس", "هیتلر",
    ]

    static let exactWords: [String] = [
        "anal", "armee", "army", "arsch", "arse", "ass",
        "asses", "blade", "blades", "chink", "chinks", "coca",
        "cock", "cocks", "coke", "convict", "coon", "coons",
        "corpse", "coup", "coups", "crack", "cum", "cums",
        "dealer", "dealers", "dick", "dicks", "dope", "droge",
        "drogen", "drug", "drugs", "dyke", "fag", "fags",
        "galgen", "gay", "gays", "gefaengnis", "gift", "giftig",
        "gook", "gooks", "goon", "goons", "gras", "gun",
        "guns", "hang", "hanged", "homo", "jail", "junkie",
        "kike", "kikes", "kill", "killed", "killer", "killers",
        "killing", "kills", "knast", "knife", "knives", "koks",
        "leiche", "leichen", "messer", "meth", "meths", "mongo",
        "naked", "narc", "narcs", "negro", "negroes", "noose",
        "nude", "nudes", "paki", "pakis", "poison", "prison",
        "puss", "rape", "raped", "raub", "rauben", "rauber",
        "raubes", "raubs", "raubst", "raubt", "raubte", "riot",
        "riots", "sex", "sexy", "shiv", "shoot", "shoots",
        "shot", "shots", "slag", "slags", "slay", "slays",
        "soldat", "soldaten", "soldier", "soldiers", "spast", "spic",
        "spics", "stab", "stabs", "syringe", "syringes", "tit",
        "tits", "tot", "tote", "totem", "toten", "toter",
        "totes", "toxic", "troops", "war", "warrior", "warriors",
        "wars", "weed", "wog", "wogs", "боец", "бойца",
        "бойцы", "бунт", "бунта", "бунты", "воин", "воина",
        "воинов", "воины", "голая", "голую", "голые", "голый",
        "дебил", "дебила", "дебилы", "дури", "дурь", "дурью",
        "жид", "жида", "жидов", "жиды", "захват", "захвата",
        "зек", "зека", "зеки", "имбецил", "кокс", "крек",
        "ломка", "ломки", "мин", "мина", "мине", "миной",
        "мину", "мины", "мятеж", "мятежа", "нагая", "нагой",
        "нары", "нах", "нож", "ножа", "ножи", "ножом",
        "ножу", "секс", "секса", "сексе", "сексом", "сексу",
        "солдат", "солдата", "солдатам", "солдатов", "солдаты", "спид",
        "стриптиз", "сука", "суке", "суки", "сукин", "сукины",
        "сукой", "суку", "трава", "травка", "травки", "травку",
        "травой", "траву", "травы", "труп", "трупа", "трупов",
        "трупы", "угнал", "угон", "хач", "хача", "хачи",
        "член", "члена", "членом", "члену", "члены", "штык",
        "яд", "яда", "ядом", "яду",
        "ابله", "افیونی", "بنگ", "تخمی", "جسد", "جق",
        "خنجر", "زنا", "زندان", "زندانه", "زندانها", "زندانی",
        "زندانیان", "زندون", "زندونی", "شیره", "عن", "قیام",
        "لز", "ممه", "منی", "نعش", "چاقو", "کس",
        "کص", "کودن", "کوس", "کونی", "گه", "گی",
        "arma", "armas", "bicha", "bichas", "cu", "cus",
        "droga", "drogas", "faca", "facas", "gay", "pelada",
        "pelado", "puta", "putas", "veado", "veados", "viado",
        "viados",
        "armada", "armadas", "armado", "armados", "asalto", "asaltos",
        "atraco", "atracos", "balas", "cagada", "cagado", "cagando",
        "cagar", "cagas", "cago", "cagó", "chinga", "chingar",
        "concha", "coño", "culero", "culo", "culos", "cártel",
        "cárteles", "dispara", "disparamos", "disparas", "dispare", "disparé",
        "drogó", "espía", "espías", "folla", "follado", "follando",
        "follar", "horca", "idiota", "idiotas", "jeringa", "jeringas",
        "joda", "jodan", "jodas", "jode", "jodes", "jodiendo",
        "jódete", "ladrona", "ladrones", "ladrón", "mamada", "mataba",
        "matado", "matamos", "matan", "matando", "mataron", "matas",
        "mataste", "maten", "maté", "mató", "militar", "militares",
        "mitin", "mitines", "municiones", "munición", "mátala", "mátalo",
        "mátame", "mátenlo", "mítines", "opio", "pene", "penes",
        "perra", "perras", "pija", "pinche", "piquete", "piquetes",
        "polla", "pollas", "porro", "porros", "preso", "presos",
        "puto", "putos", "rehenes", "rehén", "retrasado", "revuelta",
        "revueltas", "robado", "robar", "robaron", "robos", "robó",
        "soldado", "soldados", "teta", "tetas", "tiro", "tiros",
        "verga", "vergas", "violan", "violar", "violaron", "violó",
        "zorra", "zorras", "éxtasis",
        "ammo", "anus", "armeen", "bala", "betrug", "bong",
        "bongs", "bumsen", "bumst", "bumste", "busen", "butt",
        "butts", "colt", "dolch", "dolche", "flinte", "flinten",
        "fresse", "furz", "furzen", "gebumst", "gore", "gory",
        "haft", "hash", "henker", "hoden", "jailer", "jailers",
        "jap", "japs", "kacke", "kacken", "kackt", "klan",
        "klans", "klinge", "kugel", "kugeln", "lanze", "lanzen",
        "lewd", "lsd", "luder", "mata", "nippel", "nuke",
        "nuked", "nukes", "panzer", "perv", "pervert", "perverts",
        "pervs", "pimp", "pimps", "rakete", "raketen", "rob",
        "robbed", "robber", "robbers", "robbery", "robbing", "robo",
        "robs", "schiss", "shag", "shagged", "shagging", "shags",
        "speer", "speere", "spies", "spy", "spying", "sword",
        "swords", "trupp", "truppe", "truppen", "trupps", "tussi",
        "valium", "yakuza", "армией", "армии", "армию", "армия",
        "атак", "атака", "атаки", "атакой", "атаку", "геев",
        "геем", "геи", "гею", "гея", "геям", "геями",
        "геях", "доза", "дозе", "дозой", "дозу", "дозы",
        "клинка", "клинок", "курок", "лсд", "меч", "меча",
        "мечей", "мечи", "мечом", "мечу", "пулей", "пули",
        "пуль", "пулю", "пуля", "пулям", "пулями", "пушек",
        "пушка", "пушки", "пушкой", "пушку", "ствол", "ствола",
        "стволы", "стрелков", "стрелок", "сук", "танк", "танка",
        "танки", "танков", "танком", "хули", "باکره", "جنسی",
        "حبس", "رهبر", "رهبری", "سم", "سمی", "شمشیر",
        "ماشه", "مواد", "نازی", "نیزه", "گهی",
    ]

    static let hanStems: [String] = [
        "万岁", "三级片", "上吊", "上床", "上访", "下流", "专制", "专政",
        "串联", "乱伦", "乱党", "乳房", "二奶", "交火", "人妖", "人肉",
        "人质", "人贩", "他妈", "传功", "传销", "伤亡", "伤人", "伪造",
        "你妈", "侵略", "保护费", "做爱", "偷渡", "偷窃", "傻子", "傻逼",
        "内战", "军火", "军队", "冰毒", "凶器", "凶手", "凶杀", "出柜",
        "刃", "分尸", "分裂", "利刃", "制毒", "制贩", "割喉", "割脉",
        "割腕", "动员", "劫", "劫持", "劫机", "勒死", "勒索", "包养",
        "匕", "匪", "卖春", "卖淫", "占领", "卧槽", "卧轨", "卵蛋",
        "去死", "参军", "双性", "受贿", "变天", "变态", "变性", "变装",
        "可卡", "台独", "同志", "同性", "吗啡", "吸毒", "吸食", "命案",
        "团伙", "围堵", "圣战", "地雷", "垃圾", "基佬", "堵门", "士兵",
        "声援", "处女", "大便", "大麻", "女同", "奴", "奸", "妈的",
        "妓", "威胁", "娘炮", "娼", "婊", "嫖", "嫖客", "安眠药",
        "害死", "寻死", "导弹", "封路", "封锁", "射杀", "射精", "小三",
        "小便", "小偷", "小日本", "尸", "尸体", "尻", "尼玛", "尿",
        "屁", "屁股", "屁话", "屄", "屌", "屎", "屎尿", "屠戮",
        "帮派", "干你", "干死", "废物", "开火", "异议", "弄死", "引爆",
        "弩", "弹", "弹匣", "弹壳", "弹药", "强暴", "征兵", "怖",
        "性交", "性感", "性爱", "恐吓", "恐怖", "情色", "惨案", "惨死",
        "戒严", "戒断", "战争", "手淫", "手雷", "扒手", "打倒", "打手",
        "打架", "打死", "打飞机", "扫射", "找死", "抗议", "折磨", "抢劫",
        "抢夺", "抢钱", "报复", "拉屎", "拉拉", "拐卖", "捅死", "掐死",
        "接吻", "推翻", "揍死", "援交", "摇头", "摇头丸", "摔死", "撒尿",
        "撕票", "撞死", "撸管", "操", "支那", "放屁", "放荡", "政变",
        "敲诈", "整死", "斗殴", "斩首", "断头", "早泄", "春药", "智障",
        "暴乱", "暴力", "暴动", "暴徒", "服毒", "杀", "杀死", "杂种",
        "极权", "极端", "枪", "枪战", "枪支", "枪械", "核弹", "械斗",
        "棒子", "横尸", "武装", "死者", "死鬼", "殉情", "残废", "毒",
        "毒枭", "毒死", "毒贩", "毒资", "毙", "毛片", "民兵", "沦陷",
        "法轮", "注射", "洋垃圾", "洋鬼", "洗脑", "洗钱", "活埋", "海洛",
        "淫", "淫荡", "混混", "混蛋", "混账", "淹死", "清场", "港独",
        "游行", "溜冰", "溺死", "激进", "火并", "火药", "灭口", "灭门",
        "炮", "炸", "炸毁", "炸药", "烧死", "烧炭", "爆", "爆破",
        "牛逼", "牢房", "牺牲", "狗东西", "狗屎", "狙击", "独裁", "猥亵",
        "猥琐", "王八", "男同", "畜牲", "畜生", "疆独", "疯子", "瘾",
        "白痴", "白皮", "白粉", "白纸", "皮条", "监狱", "盗", "盗窃",
        "砍人", "砍死", "碎尸", "示威", "空袭", "窑子", "精液", "绑架",
        "绑票", "绝笔", "维权", "罢工", "罢市", "罢课", "联署", "肏",
        "肢解", "自尽", "自慰", "自杀", "自残", "自爆", "致幻", "色情",
        "艳照", "草泥马", "荡妇", "蕾丝", "藏独", "虐待", "血案", "血腥",
        "行凶", "行窃", "行贿", "袭击", "装逼", "裸", "诈骗", "该死",
        "请愿", "谋杀", "贩毒", "贪污", "贱", "贱人", "贱货", "贼",
        "贿赂", "赃款", "走私", "起义", "越狱", "跨性", "跳桥", "跳楼",
        "跳河", "轰击", "轰炸", "轻生", "过量", "迷药", "追杀", "造反",
        "遇害", "遗书", "遗言", "邪教", "邪说", "部队", "酷刑", "野种",
        "针管", "销赃", "镇压", "阉", "阳具", "阳痿", "阴道", "阵亡",
        "阿三", "难民", "集会", "雷管", "露骨", "静坐", "靠北", "革命",
        "颠覆", "骗", "骚", "骚乱", "鬼佬", "鬼子", "鸡巴", "鸡鸡",
        "鸦片", "黄片", "黑帮", "黑社会", "黑钱", "黑鬼", "龟头",
    ]

    private static let exactSet: Set<String> = Set(exactWords)
    private static let prefixTable = Table(stems + hanStems)
    private static let runtimeTable = Table(stems.filter { $0.count >= runtimeMinLength }
        + hanStems.filter { $0.count >= hanRuntimeMinLength })

    public static func blocks(_ word: String) -> Bool {
        var folded = word.lowercased()
        if exactSet.contains(folded) { return true }
        return folded.withUTF8 { prefixTable.matchesAt(0, $0) }
    }

    public static func containsBlocked(_ text: String) -> Bool {
        var folded = text.lowercased()
        return folded.withUTF8 { runtimeTable.scan($0) }
    }

    private struct Table {
        private let bytes: [UInt8]
        private let index: [Int32]
        private let shortest: Int

        init(_ words: [String]) {
            let encoded = words.map { Array($0.utf8) }
            var slots = [[Int]](repeating: [], count: 256)
            for (i, stem) in encoded.enumerated() {
                guard let first = stem.first else { continue }
                let slot = first < 0x80 ? Int(first) : Int(stem.count > 1 ? stem[1] : first)
                slots[slot].append(i)
            }
            var blob = [UInt8]()
            var starts = [Int32](repeating: 0, count: 257)
            var pairs = [Int32]()
            var placed = 0
            for slot in 0 ..< 256 {
                starts[slot] = Int32(placed)
                for i in slots[slot] {
                    pairs.append(Int32(blob.count))
                    pairs.append(Int32(encoded[i].count))
                    blob.append(contentsOf: encoded[i])
                    placed += 1
                }
            }
            starts[256] = Int32(placed)
            bytes = blob
            index = starts + pairs
            shortest = encoded.map(\.count).min() ?? 1
        }

        private static let bucketCount = 257

        func matchesAt(_ at: Int, _ buffer: UnsafeBufferPointer<UInt8>) -> Bool {
            bytes.withUnsafeBufferPointer { stemBytes in
                index.withUnsafeBufferPointer { table in
                    hit(at, buffer, stemBytes, table)
                }
            }
        }

        func scan(_ buffer: UnsafeBufferPointer<UInt8>) -> Bool {
            guard buffer.count >= shortest else { return false }
            let last = buffer.count - shortest
            return bytes.withUnsafeBufferPointer { stemBytes in
                index.withUnsafeBufferPointer { table in
                    var at = 0
                    while at <= last {
                        if hit(at, buffer, stemBytes, table) { return true }
                        at += 1
                    }
                    return false
                }
            }
        }

        private func hit(
            _ at: Int,
            _ buffer: UnsafeBufferPointer<UInt8>,
            _ stemBytes: UnsafeBufferPointer<UInt8>,
            _ table: UnsafeBufferPointer<Int32>,
        ) -> Bool {
            let byte = buffer[at]
            let slot: Int
            if byte < 0x80 {
                slot = Int(byte)
            } else if byte < 0xC0 || at + 1 >= buffer.count {
                return false
            } else {
                slot = Int(buffer[at + 1])
            }
            var k = Int(table[slot])
            let end = Int(table[slot + 1])
            while k < end {
                let offset = Int(table[Table.bucketCount + 2 * k])
                let length = Int(table[Table.bucketCount + 2 * k + 1])
                if at + length <= buffer.count {
                    var j = 0
                    while j < length, buffer[at + j] == stemBytes[offset + j] { j += 1 }
                    if j == length { return true }
                }
                k += 1
            }
            return false
        }
    }
}
