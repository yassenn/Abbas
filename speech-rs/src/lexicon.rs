//! Word lists: French loan words, abbreviations, units and currencies in Arabic letters.
//!
//! NEEDS A NATIVE CHECK. These spellings follow common Moroccan usage as far as the
//! author knows it; every entry should be confirmed by ear with the listening test before
//! it is trusted. Keys are lower case without accents.

/// French (and a few English) words common inside Darija speech.
pub const LOAN_WORDS: &[(&str, &str)] = &[
    ("gare", "گار"), ("train", "تران"), ("tram", "طرام"), ("tramway", "طرامواي"), ("bus", "طوبيس"),
    ("taxi", "طاكسي"), ("pharmacie", "فارماسي"), ("rendez-vous", "رونديڤو"), ("rdv", "رونديڤو"),
    ("telephone", "تيليفون"), ("portable", "پورطابل"), ("internet", "أنترنيت"), ("wifi", "ويفي"),
    ("message", "ميساج"), ("messages", "ميساجات"), ("email", "إيميل"), ("mail", "إيميل"), ("facture", "فاكتورة"),
    ("bureau", "بيرو"), ("ecole", "ليكول"), ("lycee", "ليسي"), ("docteur", "دكتور"), ("cinema", "سينما"),
    ("restaurant", "ريسطو"), ("cafe", "قهوة"), ("hotel", "أوطيل"), ("banque", "بانكا"), ("carte", "كارطة"),
    ("ticket", "تيكي"), ("billet", "بيي"), ("parking", "پاركينغ"), ("station", "سطاسيون"), ("weekend", "ويكاند"),
    ("merci", "ميرسي"), ("bonjour", "بونجور"), ("bonsoir", "بونسوار"), ("d'accord", "داكور"), ("normal", "نورمال"),
    ("deja", "ديجا"), ("donc", "دونك"), ("voila", "ڤوالا"), ("probleme", "پروبليم"), ("solution", "صوليسيون"),
    ("reunion", "ريينيون"), ("stage", "سطاج"), ("projet", "پروجي"), ("rapport", "راپور"), ("contrat", "كونطرا"),
    ("application", "أپليكاسيون"), ("applications", "أپليكاسيونات"), ("compte", "كونط"), ("code", "كود"),
    ("connexion", "كونيكسيون"), ("chargeur", "شارجور"), ("voiture", "طوموبيل"), ("auto", "طوموبيل"),
    ("camion", "كاميو"), ("moto", "موطور"), ("velo", "بيكالة"), ("avion", "طيارة"), ("aeroport", "ماطار"),
    ("hopital", "سبيطار"), ("police", "بوليس"), ("pc", "پيسي"), ("video", "ڤيديو"), ("photo", "تصويرة"),
    ("notification", "نوتيفيكاسيون"), ("notifications", "نوتيفيكاسيونات"), ("document", "دوكيمون"),
    ("documents", "دوكيمونات"), ("tache", "طاش"), ("taches", "طاشات"), ("ok", "أوكي"), ("okay", "أوكي"),
    ("sms", "إس إم إس"), ("gps", "جي پي إس"), ("tv", "تيڤي"), ("etc", "إلى آخره"), ("stp", "عافاك"), ("svp", "عافاك"),
    ("mr", "السيد"), ("mme", "السيدة"), ("dr", "دكتور"), ("tel", "تيليفون"), ("n°", "نمرة"),
];

/// French articles glued to the following loan word, as in "لاگار", "لوتران".
pub const ARTICLES: &[(&str, &str)] = &[("la", "لا"), ("le", "لو"), ("les", "لي"), ("l'", "ل"), ("un", "واحد ال"), ("une", "واحد ال")];

/// Units after a number.
pub const UNITS: &[(&str, &str)] = &[
    ("km/h", "كيلومتر فالساعة"), ("km", "كيلومتر"), ("kg", "كيلو"), ("cm", "سنتيمتر"), ("mm", "ميليمتر"),
    ("ml", "ميليلتر"), ("°c", "درجة"), ("°", "درجة"), ("gb", "جيگا"), ("go", "جيگا"), ("mb", "ميگا"), ("mo", "ميگا"),
    ("min", "دقيقة"), ("m", "متر"), ("g", "گرام"), ("l", "لتر"), ("h", "ساعة"),
];

/// Currencies after a number: `(written, spoken, hundredth)`.
pub const CURRENCIES: &[(&str, &str, &str)] = &[
    ("dhs", "درهم", "سنتيم"), ("dh", "درهم", "سنتيم"), ("mad", "درهم", "سنتيم"), ("درهم", "درهم", "سنتيم"),
    ("دراهم", "درهم", "سنتيم"), ("د.م.", "درهم", "سنتيم"), ("€", "أورو", "سنتيم"), ("eur", "أورو", "سنتيم"),
    ("euro", "أورو", "سنتيم"), ("euros", "أورو", "سنتيم"), ("$", "دولار", "سنتيم"), ("usd", "دولار", "سنتيم"),
];

/// Arabic-script abbreviations.
pub const ARABIC_ABBREVIATIONS: &[(&str, &str)] = &[("إلخ", "إلى آخره"), ("الخ", "إلى آخره")];

/// Common arabizi spellings whose Arabic spelling the letter rules get wrong.
pub const ARABIZI_WORDS: &[(&str, &str)] = &[
    ("salam", "سلام"), ("slm", "سلام"), ("labas", "لاباس"), ("m3a", "مع"), ("3la", "على"), ("3lik", "عليك"),
    ("3ndi", "عندي"), ("3ndek", "عندك"), ("3afak", "عافاك"), ("chokran", "شكرا"), ("choukran", "شكرا"),
    ("wakha", "واخا"), ("safi", "صافي"), ("bzaf", "بزاف"), ("bzzaf", "بزاف"), ("mzyan", "مزيان"),
    ("mezyan", "مزيان"), ("lyoum", "اليوم"), ("lyom", "اليوم"), ("lbare7", "البارح"), ("ghda", "غدا"),
    ("ghedda", "غدا"), ("daba", "دابا"), ("allah", "الله"), ("inchallah", "إن شاء الله"), ("nchallah", "إن شاء الله"),
    ("hamdollah", "الحمد لله"), ("hamdulillah", "الحمد لله"), ("bslama", "بسلامة"), ("la", "لا"), ("ah", "آه"),
    ("iyeh", "إييه"), ("ana", "أنا"), ("nta", "نتا"), ("nti", "نتي"), ("houwa", "هو"), ("hiya", "هي"),
    ("7na", "حنا"), ("ntouma", "نتوما"), ("houma", "هوما"), ("had", "هاد"), ("hadi", "هادي"), ("hadchi", "هادشي"),
    ("dial", "ديال"), ("dyal", "ديال"), ("dyali", "ديالي"), ("li", "لي"), ("f", "ف"), ("l", "ل"), ("o", "و"), ("w", "و"),
    ("ou", "و"), ("ma", "ما"), ("men", "من"), ("mn", "من"), ("fin", "فين"), ("chno", "شنو"), ("chnou", "شنو"),
    ("ach", "آش"), ("wach", "واش"), ("kifach", "كيفاش"), ("3lach", "علاش"), ("chkoun", "شكون"), ("ch7al", "شحال"),
    ("imta", "إمتى"), ("bikhir", "بيخير"), ("khoya", "خويا"), ("khti", "ختي"), ("sa7bi", "صاحبي"),
    ("l3chiya", "العشية"), ("sba7", "الصباح"), ("lil", "الليل"), ("dar", "الدار"), ("khdma", "الخدمة"),
    ("flous", "الفلوس"), ("lma", "الما"), ("lkhobz", "الخبز"), ("tajine", "طاجين"), ("atay", "أتاي"),
];

pub fn lookup<'a>(table: &'a [(&'a str, &'a str)], key: &str) -> Option<&'a str> {
    table.iter().find(|(k, _)| *k == key).map(|(_, v)| *v)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tables_have_unique_folded_keys() {
        for table in [LOAN_WORDS, ARTICLES, UNITS, ARABIZI_WORDS] {
            let mut seen = std::collections::HashSet::new();
            for (k, v) in table {
                assert!(seen.insert(*k), "duplicate key {k}");
                assert_eq!(*k, k.to_lowercase(), "key not lower case: {k}");
                assert!(!v.is_empty() && !k.chars().any(|c| "éèêàçùôî".contains(c)), "{k}");
            }
        }
        assert_eq!(lookup(LOAN_WORDS, "gare"), Some("گار"));
        assert_eq!(lookup(LOAN_WORDS, "zzz"), None);
    }
}
