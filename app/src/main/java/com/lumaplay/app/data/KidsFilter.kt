package com.lumaplay.app.data

import java.text.Normalizer

object KidsFilter {

    val DEFAULT_ALLOWLIST = listOf(
        "casa magica da gabby", "bluey", "doozie", "caezinhos", "puppy dog pals",
        "pokemon", "captain tsubasa", "capitao tsubasa", "super campeoes",
        "carros", "carros na estrada", "mickey", "minnie", "pato donald", "pateta",
        "princesa sofia", "elena de avalor", "doutora brinquedos", "doug",
        "peanuts", "charlie brown", "snoopy", "sonic", "fancy nancy", "spidey",
        "vera e o reino", "true and the rainbow", "dora, a aventureira", "dora a aventureira",
        "dora e seus amigos", "go, diego, go", "patrulha canina", "paw patrol",
        "peppa pig", "galinha pintadinha", "mundo bita", "turma da monica",
        "toy story", "procurando nemo", "procurando dory", "frozen", "moana", "encanto",
        "o rei leao", "a guarda do leao", "madagascar", "pinguins de madagascar",
        "meu malvado favorito", "minions", "divertida mente", "shrek", "gato de botas",
        "kung fu panda", "como treinar o seu dragao", "bob esponja", "kamp koral",
        "scooby-doo", "scooby doo", "tom e jerry", "tom & jerry", "looney tunes", "pernalonga",
        "miraculous", "ladybug", "masha e o urso", "pj masks", "pocoyo", "octonautas",
        "pica-pau", "garfield", "shaun, o carneiro", "shaun o carneiro", "smurfs",
        "cocomelon", "blaze e os monster", "george, o curioso", "barbie", "super wings",
        "gumball", "ursos sem curso", "os incriveis", "monstros s.a", "universidade monstros",
        "enrolados", "cinderela", "a bela e a fera", "branca de neve", "aladdin", "ratatouille",
        "wall-e", "up: altas aventuras", "up - altas aventuras", "luca", "viva: a vida e uma festa",
        "elemental", "zootopia", "detona ralph", "wifi ralph", "operacao big hero",
        "trolls", "sing:", "sing 2", "pets: a vida secreta", "a era do gelo",
        "hotel transilvania", "os croods", "super mario bros", "paddington", "chaves", "chapolin",
        "mansao foster", "meu amigaozao", "show da luna", "detetives do predio azul",
        "irmao do jorel", "peixonauta", "cocorico", "castelo ra-tim-bum", "sitio do picapau",
        "ben 10", "jovens titas em acao", "beyblade", "digimon"
    )

    private val LIVE_ALLOWLIST = listOf(
        "discovery kids", "cartoon network", "cartoonito", "disney channel",
        "disney junior", "disney jr", "gloob", "gloobinho", "nick jr", "nickelodeon",
        "dreamworks", "zoomoo", "tv ra tim bum", "baby tv", "babytv",
        "box kids", "playkids", "tv kids", "urban kids", "+sbt tv kids"
    )

    private val SAFETY_BLOCKLIST = listOf(
        "maldicao", "armageddon", "carros unicos", "quatro cavaleiros", "assassin",
        "morte", "mortos", "terror", "vinganca", "vingadora", "pedofil", "bilionar",
        "usurpadora", "desencanto", "sombrio", "sangue", "auschwitz", "acumuladores",
        "velozes", "milionario", "virgem", "amante", "pecado", "crime", "homicidio",
        "zumbi", "demonio", "inferno", "diabo", "apocalipse", "massacre", "18+",
        "xxx", "erotico", "proibido", "sequestro", "carcere", "noite de terror"
    )

    private fun normalize(s: String): String {
        val nfd = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        return nfd.replace(Regex("[\\p{InCombiningDiacriticalMarks}]"), "")
    }

    private fun compilePhraseRegex(list: List<String>): Regex? {
        val clean = list.map { normalize(it).trim() }.filter { it.length >= 2 }
        if (clean.isEmpty()) return null
        val pattern = "(?:^|[^a-z0-9])(" + clean.joinToString("|") { Regex.escape(it) } + ")(?:$|[^a-z0-9])"
        return Regex(pattern, RegexOption.IGNORE_CASE)
    }

    private val blockRegex = Regex(SAFETY_BLOCKLIST.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
    private val liveRegex = compilePhraseRegex(LIVE_ALLOWLIST)

    // Pre-compiled regex cache per allowlist key (avoids recompiling regex 22,000+ times)
    @Volatile private var cachedKey: String = ""
    @Volatile private var cachedAllowRegex: Regex? = null

    private fun getAllowRegex(profile: UserProfile): Regex? {
        val list = profile.kidsAllowlist.ifEmpty { DEFAULT_ALLOWLIST }
        val key = list.joinToString("|")
        if (key != cachedKey) {
            cachedAllowRegex = compilePhraseRegex(list)
            cachedKey = key
        }
        return cachedAllowRegex
    }

    fun isAllowedTitle(name: String, profile: UserProfile): Boolean {
        if (!profile.isKids) return true
        val n = normalize(name).trim()
        if (n.isEmpty() || blockRegex.containsMatchIn(n)) return false
        val rx = getAllowRegex(profile) ?: return false
        return rx.containsMatchIn(n)
    }

    fun isAllowedChannel(name: String, profile: UserProfile): Boolean {
        if (!profile.isKids) return true
        val n = normalize(name).trim()
        if (n.isEmpty() || blockRegex.containsMatchIn(n)) return false
        return liveRegex?.containsMatchIn(n) == true
    }
}
