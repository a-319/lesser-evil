package restrictions

// Hebrew translates every reason and note in the catalog. A test fails for one without a
// translation, so the pages never fall back to English in the middle of Hebrew.
var Hebrew = map[string]string{
	oneUser:   "באייפון יש משתמש אחד ואין פרופיל עבודה",
	wifiList:  "באייפון אי אפשר למנוע שינויי Wi-Fi בלי רשימה קבועה של רשתות מותרות, שהיא הגדרה נפרדת",
	noSetting: "אין באייפון הגדרה כזו ששרת ניהול יכול לנעול",

	"AirDrop is how an iPhone shares over Bluetooth":                                                     "באייפון שיתוף בבלוטות' נעשה דרך AirDrop",
	"AirDrop is the iPhone's direct Wi-Fi sharing":                                                       "באייפון שיתוף ישיר ב־Wi-Fi נעשה דרך AirDrop",
	"An iPhone cannot pause an app; it is hidden and cannot be opened, the same as hiding":               "אייפון לא יכול להשהות אפליקציה; היא מוסתרת ואי אפשר לפתוח אותה, כמו בהסתרה",
	"An iPhone has no Android Beam":                                                                      "באייפון אין Android Beam",
	"An iPhone has no hidden games in its settings":                                                      "באייפון אין משחקים נסתרים בהגדרות",
	"An iPhone has no per-app setting like this":                                                         "באייפון אין הגדרה כזו לכל אפליקציה",
	"An iPhone has no quick switch for the camera":                                                       "באייפון אין מתג מהיר למצלמה",
	"An iPhone has no quick switch for the microphone":                                                   "באייפון אין מתג מהיר למיקרופון",
	"An iPhone has no safe mode":                                                                         "באייפון אין מצב בטוח",
	"Auto-Lock can be given a maximum by a passcode payload, not locked":                                 "לנעילה האוטומטית אפשר לקבוע מקסימום בהגדרת קוד הגישה, לא לנעול אותה",
	"Bluetooth cannot be turned off by a management server, only kept as it is (see Bluetooth settings)": "שרת ניהול לא יכול לכבות בלוטות', רק להשאיר אותו כמו שהוא (ראה הגדרות בלוטות')",
	"Cellular data per app can only be kept as the user set it, not switched off":                        "נתונים סלולריים לכל אפליקציה אפשר רק להשאיר כמו שהמשתמש קבע, לא לכבות",
	"No app or server can hide the iPhone's status bar":                                                  "שום אפליקציה או שרת לא יכולים להסתיר את שורת המצב של האייפון",
	"No computer can pair with the device":                                                               "שום מחשב לא יכול להתחבר למכשיר",
	"No new configuration profiles can be installed":                                                     "אי אפשר להתקין פרופילי הגדרות חדשים",
	"Only iMessage; plain text messages still work":                                                      "רק iMessage; הודעות SMS רגילות עדיין עובדות",
	"Private DNS is set by a DNS settings payload, not locked by a restriction":                          "DNS פרטי נקבע בהגדרת DNS נפרדת, לא בהגבלה",
	"Removing apps can only be blocked for all apps at once (the uninstall restriction)":                 "אפשר לחסום הסרה רק לכל האפליקציות יחד (הגבלת הסרת אפליקציות)",
	"Roaming is a setting a management server can switch, not lock":                                      "נדידה היא הגדרה ששרת ניהול יכול להעביר, לא לנעול",
	"The hotspot stays as it is now; if it is off, it cannot be turned on":                               "הנקודה החמה נשארת כמו שהיא עכשיו; אם היא כבויה, אי אפשר להדליק אותה",
	"The password of a network installed by a profile is never shown or shared":                          "הסיסמה של רשת שהותקנה בפרופיל אף פעם לא מוצגת או משותפת",
	"Wi-Fi is kept on":                        "ה־Wi-Fi נשאר דולק",
	"iOS shows no app error dialogs":          "iOS לא מציג חלונות שגיאה של אפליקציות",
	"iPhone apps cannot draw over other apps": "אפליקציות באייפון לא יכולות להופיע מעל אפליקציות אחרות",
}
