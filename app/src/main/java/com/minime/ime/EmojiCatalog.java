package com.minime.ime;

/** Offline Unicode strings, including complete variation/skin-tone sequences. */
final class EmojiCatalog {
    static final String[] CATEGORIES = {"笑脸", "手势", "动物", "美食", "旅行", "运动", "物品", "符号"};
    static final String[][] ITEMS = {
        ("😀 😃 😄 😁 😆 😅 😂 😊 🙂 😉 😍 😘 😋 😎 😇 😏 😐 😑 😒 😔 😢 😭 😤 😡 😱 😳 😴 😷 🤔 🤗").split(" "),
        ("👍 👎 👏 🙌 🙏 👌 ✌️ 👋 💪 👊 ✊ ☝️ 👆 👇 👈 👉 👐 ✋ 🖐️ 🤝 👍🏻 👍🏼 👍🏽 👍🏾 👍🏿 👨‍👩‍👧‍👦").split(" "),
        ("🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐔 🐧 🐦 🦆 🐝 🦋 🐢 🐬 🐳 🌸 🌻 🌷 🌹 🌲 🌴").split(" "),
        ("🍎 🍏 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🍒 🍑 🍍 🥝 🍅 🍆 🌽 🥕 🍞 🧀 🍳 🍔 🍟 🍕 🌭 🍜 🍚 🍣 🍰 🎂 🍦 🍫 🍬 ☕ 🍵 🍺 🍷").split(" "),
        ("🚗 🚕 🚌 🚎 🚓 🚑 🚒 🚚 🚲 🏍️ 🚂 🚆 🚄 🚇 ✈️ 🚀 🚁 ⛵ 🚢 🏠 🏢 🏫 🏥 🏨 🗼 🗽 🗻 🏖️ 🌅 🌄").split(" "),
        ("⚽ 🏀 🏈 ⚾ 🎾 🏐 🎱 🏓 🏸 🏒 🏑 🏏 ⛳ 🏹 🎣 🥊 🥋 ⛸️ 🎿 🏂 🏊 🚴 🏃 🏆 🥇 🥈 🥉 🎮 🎲 🎯").split(" "),
        ("📱 💻 ⌨️ 🖥️ 🖨️ 🖱️ 📷 📸 📹 🎥 📺 📻 ⏰ ⌚ 💡 🔦 🔋 🔌 💰 💳 💎 🔑 🔒 🔓 ✉️ 📦 📚 📖 📝 ✏️ 🖊️ 📌 📎 ✂️ 🎁 🎈").split(" "),
        ("❤️ 🧡 💛 💚 💙 💜 🖤 💔 💕 💖 💯 ✅ ❌ ❗ ❓ ⚠️ 🚫 ⭕ 🔴 🔵 ⭐ 🌟 ✨ 💥 🔥 ☀️ 🌙 ☁️ ☔ ❄️ 🎵 🎶 ♻️ 🆗 🆒 🆕").split(" ")
    };

    static boolean contains(String value) {
        for (String[] category : ITEMS)
            for (String emoji : category) if (emoji.equals(value)) return true;
        return false;
    }

    static int trailingLength(CharSequence before) {
        String text = before.toString();
        int longest = 0;
        for (String[] category : ITEMS)
            for (String emoji : category)
                if (emoji.length() > longest && text.endsWith(emoji)) longest = emoji.length();
        return longest;
    }
}
