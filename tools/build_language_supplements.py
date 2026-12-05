#!/usr/bin/env python3
"""Build clean-room English and mixed-text offline completion supplements.

English asset: derived strictly from the bundled SCOWL/Hunspell en_US spelling
dictionary (tools/lexicon/english-spelling/en_US.dic + en_US.aff, MIT-like)
plus project-authored core frequency tiers. Zero unlicensed third-party CSVs.

Mixed asset: validated copy of project-authored tools/lexicon/mixed-curated.tsv.
"""
import hashlib
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[1]
SPELLING_DIR = ROOT / "tools/lexicon/english-spelling"
MIXED_SOURCE = ROOT / "tools/lexicon/mixed-curated.tsv"
ASSETS = ROOT / "app/src/main/assets"

# Project-authored everyday English priority tiers (ranking hints only; every
# entry is independently validated against SCOWL en_US).
CORE_HIGH = (
    "a i the be to of and in that have it for not on with he as you do at "
    "this but his by from they we say her she or an will my one all would "
    "there their what so up out if about who get which go me when make can "
    "like time no just him know take people into year your good some could "
    "them see other than then now look only come its over think also back "
    "after use two how our work first well way even new want because any "
    "these give day most us are was were been has had did does doing done "
    "is am being may might must shall should could would can cannot yes no "
    "ok okay hello hi hey thanks thank please sorry welcome morning evening "
    "night today tomorrow yesterday week month year time now later soon "
    "here there where why how what who when which right left good great "
    "nice fine sure true false real best better more much many very really "
    "actually probably already always never maybe still again too also "
    "please help need want know think feel love like hope wish check send "
    "call text email phone message chat meeting schedule project plan task "
    "report review update version release build test code bug fix data file "
    "folder link page site app web open close save copy paste edit delete "
    "search find share download upload login password account user profile "
    "friend friends friendship family home office school work job team "
    "company manager client server cloud local offline online mobile desktop "
    "android apple google windows linux mac phone laptop screen keyboard "
    "money price cost pay order buy sell bank card bill invoice tax "
    "happy birthday congratulations weekend holiday travel hotel flight "
    "train ticket food coffee tea water lunch dinner breakfast weather"
).split()

CORE_MED = (
    "able about above accept access account across act action active add "
    "address admin advance advice affect afford afraid after again against "
    "age agency agenda agree ahead air airport alarm album alert allow "
    "almost alone along already also always amazing amount analysis analyze "
    "ancient angle animal announce annual another answer anyone anything "
    "anyway anywhere apart apartment appear apply appoint approach approve "
    "area argue arm around arrange arrive art article artist aside ask "
    "aspect asset assign assist assume assure attach attack attempt attend "
    "attention attitude attract audio audit author authority auto available "
    "average avoid awake award aware away awesome baby back background "
    "backup bad bag balance ball ban band bank bar base basic basis basket "
    "bath battery battle beach bear beat beautiful became because become "
    "bed bedroom beer before begin behavior behind believe belong below "
    "belt bench benefit beside best bet better between beyond bias bicycle "
    "bid big bike bill billion bind biology bird birth birthday bit bite "
    "black blade blame blank blind block blog blood blow blue board boat "
    "body boil bold bomb bond bone bonus book boom boost boot border bore "
    "born borrow boss both bother bottle bottom bounce bound bow bowl box "
    "boy brain branch brand brave bread break breakfast breath breathe "
    "brick bridge brief bright bring broad broken brother brown brush "
    "budget buffer bug build building bulk bullet bunch burden bureau burn "
    "burst bus business busy but butter button buy buyer bye cabin cable "
    "cache cafe cake calculate calendar call calm camera camp campaign "
    "campus can cancel cancer candidate candle candy cap capable capacity "
    "capital captain capture car carbon card care career careful carry case "
    "cash cast castle cat catalog catch category cause ceiling celebrate "
    "cell center central century cereal certain chain chair chairman "
    "challenge chamber champion chance change channel chapter character "
    "charge charity chart chase cheap cheat check cheek cheese chef "
    "chemical chemistry chest chicken chief child childhood chip chocolate "
    "choice choose church cigarette circle circuit cite citizen city civil "
    "claim class classic classroom clean clear clerk click client climate "
    "climb clinic clip clock close closely closer cloth clothes cloud club "
    "clue cluster coach coal coast coat code coffee coin cold collapse "
    "colleague collect collection college color column combine come comedy "
    "comfort comfortable command comment commercial commission commit "
    "committee common communicate community compact company compare compete "
    "competition complain complaint complete complex component compose "
    "compound comprehensive compute computer concentrate concept concern "
    "concert conclude conclusion concrete condition conduct conference "
    "confidence confident confirm conflict confuse connect connection "
    "conscious consensus consequence consider consist consistent constant "
    "construct consult consumer contact contain container content contest "
    "context continue contract contrast contribute control convenient "
    "convention conversation convert convince cook cookie cool cooperate "
    "coordinate copy core corn corner corporate correct cost cotton couch "
    "could council count counter country county couple courage course court "
    "cousin cover cow crack craft crash crazy cream create creative credit "
    "crew crime criminal crisis crisp criteria critic critical crop cross "
    "crowd crucial cruel cruise crush cry crystal cultural culture cup "
    "curious currency current curriculum curtain curve custom customer cut "
    "cute cycle dad daily damage dance danger dangerous dare dark data "
    "database date daughter dawn day dead deal dealer dear death debate "
    "debt decade decent decide decision deck declare decline decorate "
    "decrease dedicate deep defeat defend defense deficit define definite "
    "degree delay delete delicate deliver delivery demand democracy "
    "demonstrate deny depart department depend deposit depress depth "
    "deputy derive describe desert deserve design designer desire desk "
    "desperate despite destroy detail detect determine develop device devil "
    "devote dialogue diamond diary dictionary die diet differ difference "
    "different difficult difficulty dig digital dignity dimension dining "
    "dinner direct direction director dirt dirty disable disagree disappear "
    "disappoint disaster disc discipline disclose discount discover "
    "discovery discuss discussion disease dish disk dismiss display "
    "distance distant distinct distinguish distribute district disturb "
    "diverse divide division divorce doctor document dog dollar domain "
    "domestic dominant dominate donate door dose double doubt down "
    "download downtown dozen draft drag drama dramatic draw drawer drawing "
    "dream dress drift drill drink drive driver drop drug drum dry due "
    "dull dump during dust duty dynamic each eager ear early earn earth "
    "ease easily east eastern easy eat echo economic economy edge edit "
    "edition editor educate education effect effective efficiency efficient "
    "effort egg eight either elbow elder elect election electric electronic "
    "element elephant elevate elevator eleven eliminate elite else email "
    "embarrass embrace emerge emergency emotion emphasis emphasize employ "
    "employee employer employment empty enable encounter encourage end "
    "endless endorse enemy energy enforce engage engine engineer enhance "
    "enjoy enormous enough ensure enter enterprise entertain enthusiasm "
    "entire entitle entrance entry envelope environment episode equal "
    "equip equipment equity equivalent era erase error escape especially "
    "essay essential establish estate estimate eternal ethic ethnic "
    "evaluate even evening event eventually ever every everybody everyday "
    "everyone everything everywhere evidence evil evolution evolve exact "
    "exam examine example exceed excellent except exception exchange "
    "excite excitement exciting exclude excuse execute executive exercise "
    "exhibit exist existence exit expand expect expense expensive "
    "experience experiment expert explain explicit explode explore export "
    "expose exposure express expression extend extension extensive extent "
    "external extra extraordinary extreme eye fabric face facility fact "
    "factor factory faculty fade fail failure fair fairly faith fall false "
    "fame familiar family famous fan fancy fantastic far farm farmer "
    "fashion fast fat fatal father fault favor favorite fear feature "
    "federal fee feed feedback feel feeling fellow female fence festival "
    "fetch fever few fiber fiction field fifteen fifth fifty fight figure "
    "file fill film filter final finally finance financial find finding "
    "fine finger finish fire firm first fiscal fish fit fitness five fix "
    "flag flame flash flat flavor flee flesh flexible flight flip float "
    "flood floor flour flow flower fluid flush fly focus fog fold folk "
    "follow following food fool foot football for forbid force forecast "
    "foreign forest forever forget forgive fork form formal format former "
    "formula forth fortune forty forum forward fossil foster found "
    "foundation founder fountain four fourth fraction fragile frame "
    "framework frank free freedom freeze frequent fresh friction friday "
    "fridge friend friendly friendship frighten frog from front frost "
    "fruit frustrate fry fuel full fully fun function fund fundamental "
    "funeral funny fur furniture furthermore future gain galaxy gallery "
    "gamble game gang gap garage garbage garden garlic gas gate gather "
    "gauge gaze gear gender gene general generate generation generous "
    "genetic genius gentle genuine geography gesture get ghost giant gift "
    "girl girlfriend give glad glance glass global globe gloom glory glove "
    "glow glue go goal goat god gold golden golf gone good goodbye goods "
    "gorgeous govern government governor grab grace grade gradual graduate "
    "grain grand grandfather grandmother grant grape graph grasp grass "
    "grateful grave gravity gray great green greet grief grill grin grind "
    "grip grocery groom gross ground group grow growth guarantee guard "
    "guess guest guide guideline guilt guilty guitar gulf gun guy gym "
    "habit habitat hair half hall halt hammer hand handful handle handsome "
    "hang happen happy harbor hard hardly hardware harm harmony harvest "
    "hat hate have hazard head headline headquarters heal health healthy "
    "heap hear hearing heart heat heaven heavy heel height heir helicopter "
    "hell hello helmet help helpful hence her herb here heritage hero "
    "hesitate hey hidden hide high highlight highly highway hill him "
    "himself hint hip hire his historian historic historical history hit "
    "hobby hockey hold hole holiday hollow holy home homeless homework "
    "honest honey honor hook hope horizon horn horror horse hospital host "
    "hot hotel hour house household housing how however huge human humble "
    "humor hundred hunger hungry hunt hurry hurt husband hypothesis"
).split()


def digest(path):
    return hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest()


def parse_scowl_words(dic_path, aff_path):
    """Expand lowercase US English words directly from SCOWL en_US .dic/.aff."""
    # Parse simple SFX rules from en_US.aff for common inflections (S, D, G, R, Y).
    sfx_rules = {}
    allowed_flags = {"S", "D", "G", "R", "T", "Y", "N", "X"}
    for line in aff_path.read_text(encoding="utf-8", errors="ignore").splitlines():
        parts = line.split()
        if len(parts) >= 5 and parts[0] == "SFX" and parts[1] in allowed_flags and parts[2] not in ("Y", "N"):
            flag, strip, add, cond = parts[1], parts[2], parts[3].split("/")[0], parts[4]
            if not add.isalpha():
                continue
            sfx_rules.setdefault(flag, []).append((strip, add, re.compile(cond + "$")))

    stems = set()
    inflected = set()
    lines = dic_path.read_text(encoding="utf-8", errors="ignore").splitlines()[1:]
    for line in lines:
        if not line or line.startswith("#"):
            continue
        if "/" in line:
            word, flags = line.split("/", 1)
        else:
            word, flags = line, ""
        word = word.strip()
        if not re.fullmatch(r"[a-z]{2,20}", word):
            continue
        stems.add(word)
        for ch in flags:
            for strip, add, cond_re in sfx_rules.get(ch, ()):
                if cond_re.search(word):
                    base = word if strip == "0" else (word[:-len(strip)] if word.endswith(strip) else None)
                    if base is not None:
                        cand = base + add
                        if re.fullmatch(r"[a-z]{2,20}", cand):
                            inflected.add(cand)
    return stems, inflected


def build_english():
    dic_path = SPELLING_DIR / "en_US.dic"
    aff_path = SPELLING_DIR / "en_US.aff"
    stems, inflected = parse_scowl_words(dic_path, aff_path)
    valid = stems | inflected | {"a", "i"}

    high_rank = {w: 100000 - i * 100 for i, w in enumerate(dict.fromkeys(CORE_HIGH))}
    med_rank = {w: 20000 - i * 10 for i, w in enumerate(dict.fromkeys(CORE_MED))}

    # Keep all SCOWL base stems + core inflected words (e.g. thanks, friends, working)
    # so lookup stays fast (<25ms) and APK stays compact.
    core_words = set(high_rank) | set(med_rank)
    selected = set(stems) | {"a", "i"}
    for w in inflected:
        if w in core_words or (w.endswith("s") and w[:-1] in core_words) \
                or (w.endswith("es") and w[:-2] in core_words) \
                or (w.endswith("ed") and (w[:-2] in core_words or w[:-1] in core_words)) \
                or (w.endswith("ing") and (w[:-3] in core_words or (w[:-3] + "e") in core_words)):
            selected.add(w)

    rows = []
    for key in sorted(selected):
        if key not in valid:
            continue
        word = "I" if key == "i" else key
        if key in high_rank:
            weight = high_rank[key]
        elif key in med_rank:
            weight = med_rank[key]
        elif key in stems:
            # Prefer shorter everyday base stems over obscure long terms.
            weight = max(10, 500 - len(key) * 20)
        else:
            weight = max(20, 1200 - len(key) * 30)
        rows.append((word, key, weight))

    out = ASSETS / "english.tsv"
    out.write_text(
        "# Clean-room English completion list from SCOWL en_US (MIT-like)\n"
        "# word\tinput_key\tweight\n"
        + "".join(f"{w}\t{k}\t{wt}\n" for w, k, wt in rows),
        encoding="utf-8",
    )
    return out, len(rows), dic_path, aff_path


def build_mixed():
    seen = set()
    rows = []
    for line in MIXED_SOURCE.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        word, key, wt = line.split("\t")[:3]
        if not re.fullmatch(r"[a-z]{1,40}", key):
            raise ValueError(f"Invalid mixed input key: {line}")
        weight = int(wt)
        if weight <= 0:
            raise ValueError(f"Invalid mixed weight: {line}")
        if (word, key) in seen:
            raise ValueError(f"Duplicate mixed entry: {word}/{key}")
        seen.add((word, key))
        rows.append((word, key, weight))
    rows.sort(key=lambda r: (r[1], r[0]))
    out = ASSETS / "mixed.tsv"
    out.write_text(
        "# Clean-room project-authored Han-English mixed completion list\n"
        "# word\tinput_key\tweight\n"
        + "".join(f"{w}\t{k}\t{wt}\n" for w, k, wt in rows),
        encoding="utf-8",
    )
    return out, len(rows)


def main():
    en_out, en_count, dic_path, aff_path = build_english()
    mx_out, mx_count = build_mixed()
    manifest = {
        "edition": "MiniIME-1.36.0-PlanA-CleanRoom",
        "english_source": "SCOWL en_US 2020.12.07 (MIT-like) via tools/lexicon/english-spelling/",
        "english_total_words": en_count,
        "english_sha256": digest(en_out),
        "mixed_source": "Project-authored tools/lexicon/mixed-curated.tsv",
        "mixed_total_words": mx_count,
        "mixed_sha256": digest(mx_out),
        "spelling_dic_sha256": digest(dic_path),
        "spelling_aff_sha256": digest(aff_path),
        "stocks_status": "removed (empty clean-room stub; no open-data license on exchange tables)",
    }
    (ROOT / "tools/lexicon/clean-language-supplements.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(json.dumps(manifest, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
