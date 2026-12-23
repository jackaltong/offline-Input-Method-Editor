import com.minime.ime.KeySoundStore;
import com.minime.ime.SkinRedeemStore;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;

/**
 * Unit tests for hidden skin & keystroke sound-pack redeem registries, 44.1 kHz DSP PCM
 * synthesizers, 3D Taubin heart geometry, and easter-egg isolation invariants.
 */
public final class SkinRedeemTest {
    private static int checks = 0;
    private static int failures = 0;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL: " + name);
        }
    }

    private static void checkWav(String label, byte[] wav, int minSamples, int maxSamples) {
        check(label + " non-null & header >=44", wav != null && wav.length > 44);
        if (wav == null || wav.length <= 44) return;
        check(label + " RIFF magic", wav[0] == 'R' && wav[1] == 'I' && wav[2] == 'F' && wav[3] == 'F');
        check(label + " WAVE magic", wav[8] == 'W' && wav[9] == 'A' && wav[10] == 'V' && wav[11] == 'E');
        check(label + " data magic", wav[36] == 'd' && wav[37] == 'a' && wav[38] == 't' && wav[39] == 'a');
        int samples = (wav.length - 44) / 2;
        check(label + " sample count in range (" + samples + ")", samples >= minSamples && samples <= maxSamples);
        int maxAmp = 0;
        for (int i = 44; i + 1 < wav.length; i += 2) {
            short s = (short) ((wav[i] & 0xFF) | ((wav[i + 1] & 0xFF) << 8));
            int a = Math.abs((int) s);
            if (a > maxAmp) maxAmp = a;
        }
        check(label + " audible peak amplitude (" + maxAmp + ")", maxAmp >= 20000 && maxAmp <= 32767);
    }

    public static void main(String[] args) throws Exception {
        // 1. Active hidden skin redeem code (motianlun -> ocean_ferris); removed abstract skins rejected
        check("motianlun -> ocean_ferris",
                SkinRedeemStore.SKIN_OCEAN_FERRIS.equals(SkinRedeemStore.resolveSkinId("motianlun")));
        check("MOTIANLUN uppercase trimmed",
                SkinRedeemStore.SKIN_OCEAN_FERRIS.equals(SkinRedeemStore.resolveSkinId("  MoTianLun \n")));
        check("removed codes no longer resolve",
                SkinRedeemStore.resolveSkinId("tonghuatuo") == null
                        && SkinRedeemStore.resolveSkinId("xzmm") == null
                        && SkinRedeemStore.resolveSkinId("rzjs") == null);
        check("null/empty/music rejected as skin code",
                SkinRedeemStore.resolveSkinId(null) == null
                        && SkinRedeemStore.resolveSkinId("") == null
                        && SkinRedeemStore.resolveSkinId("music") == null);

        String csv = SkinRedeemStore.unlockInCsv("", SkinRedeemStore.SKIN_OCEAN_FERRIS);
        csv = SkinRedeemStore.unlockInCsv(csv, SkinRedeemStore.SKIN_OCEAN_FERRIS);
        Set<String> unlocked = SkinRedeemStore.parseUnlocked("christmas_dance, " + csv + ", golden_summit");
        check("parser retains valid ocean_ferris & drops removed IDs",
                unlocked.size() == 1 && unlocked.contains(SkinRedeemStore.SKIN_OCEAN_FERRIS));
        check("ferris label", "🎡 海面摩天轮".equals(SkinRedeemStore.labelFor(SkinRedeemStore.SKIN_OCEAN_FERRIS)));

        // 2. Keystroke sound redeem registry & default silent state
        check("music valid sound code", KeySoundStore.isValidRedeemCode("music"));
        check("MUSIC uppercase trimmed valid", KeySoundStore.isValidRedeemCode("  MUSIC "));
        check("empty/wrong sound codes rejected",
                !KeySoundStore.isValidRedeemCode("") && !KeySoundStore.isValidRedeemCode("motianlun"));
        check("3 sound packs registered (none + 2)", KeySoundStore.SOUND_IDS.length == 3);
        check("default index 0 is silent none", KeySoundStore.SOUND_NONE.equals(KeySoundStore.SOUND_IDS[0]));
        check("removed wow pack rejected", !KeySoundStore.isValidSoundId("wow"));
        check("crisp sound renamed to 清脆音",
                KeySoundStore.labelFor(KeySoundStore.SOUND_MECHANICAL).contains("清脆音"));

        // 3. 44.1 kHz Studio DSP PCM synthesizer quality checks
        check("44.1 kHz sample rate", KeySoundStore.SAMPLE_RATE == 44100);
        checkWav("bubble", KeySoundStore.synthesizeBubbleWav(), 3000, 5000);
        checkWav("crisp normal", KeySoundStore.synthesizeMechanicalWav(false), 2500, 4500);
        checkWav("crisp deep", KeySoundStore.synthesizeMechanicalWav(true), 2500, 4500);

        // 4. Source audits: intro-page isolation, true 3D Taubin heart, removed skins gone, no plaintext codes
        if (args.length >= 1) {
            File root = new File(args[0]);
            String setup = new String(Files.readAllBytes(
                    new File(root, "app/src/main/java/com/minime/ime/SetupActivity.java").toPath()), StandardCharsets.UTF_8);
            String intro = new String(Files.readAllBytes(
                    new File(root, "app/src/main/java/com/minime/ime/IntroFeatureCards.java").toPath()), StandardCharsets.UTF_8);
            String skinStore = new String(Files.readAllBytes(
                    new File(root, "app/src/main/java/com/minime/ime/SkinRedeemStore.java").toPath()), StandardCharsets.UTF_8);
            String soundStore = new String(Files.readAllBytes(
                    new File(root, "app/src/main/java/com/minime/ime/KeySoundStore.java").toPath()), StandardCharsets.UTF_8);
            String soundEngine = new String(Files.readAllBytes(
                    new File(root, "app/src/main/java/com/minime/ime/KeySoundEngine.java").toPath()), StandardCharsets.UTF_8);
            String tree3d = new String(Files.readAllBytes(
                    new File(root, "app/src/main/java/com/minime/ime/ChristmasTree3DRenderer.java").toPath()), StandardCharsets.UTF_8);

            check("ChristmasDanceRenderer removed",
                    !new File(root, "app/src/main/java/com/minime/ime/ChristmasDanceRenderer.java").exists());
            check("SetupActivity hides all easter eggs",
                    !setup.contains("海面摩天轮") && !setup.contains("兑换码"));
            check("IntroFeatureCards hides all easter eggs",
                    !intro.contains("海面摩天轮") && !intro.contains("兑换码"));
            check("SkinRedeemStore hides plaintext motianlun code", !skinStore.contains("motianlun"));
            check("KeySoundStore hides plaintext music code", !soundStore.contains("\"music\""));
            check("KeySoundEngine uses USAGE_MEDIA AudioTrack (not muted STREAM_SYSTEM)",
                    soundEngine.contains("USAGE_MEDIA") && soundEngine.contains("AudioTrack"));
            check("ChristmasTree3DRenderer uses 3D Taubin heart equation & has ZERO text",
                    tree3d.contains("2.25f * z2") && tree3d.contains("0.1125f * z2 * y3")
                            && !tree3d.contains("647") && !tree3d.contains("Merry Christmas")
                            && !tree3d.contains("drawText"));
        }

        System.out.printf("SkinRedeemTest %s: %d checks%n", failures == 0 ? "PASS" : "FAIL", checks);
        if (failures > 0) System.exit(1);
    }
}
