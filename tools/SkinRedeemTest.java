import com.minime.ime.KeySoundStore;
import com.minime.ime.SkinRedeemStore;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;

/**
 * Unit tests for hidden skin & keystroke sound-pack registries, 44.1 kHz DSP PCM
 * synthesizers, 3D Taubin heart geometry, and UI isolation invariants.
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
        // 1. Skin registry invariants (normalization, rejection of invalid codes, CSV persistence)
        check("normalize trims & lowercases", "sample_code".equals(SkinRedeemStore.normalize("  SaMpLe_CoDe \n")));
        check("normalize null -> empty", "".equals(SkinRedeemStore.normalize(null)));
        check("null/empty/invalid skin codes rejected",
                SkinRedeemStore.resolveSkinId(null) == null
                        && SkinRedeemStore.resolveSkinId("") == null
                        && SkinRedeemStore.resolveSkinId("invalid_code_000") == null);
        check("registered hidden skin list non-empty", SkinRedeemStore.allHiddenSkinIds().length >= 1);

        String csv = SkinRedeemStore.unlockInCsv("", SkinRedeemStore.SKIN_OCEAN_FERRIS);
        csv = SkinRedeemStore.unlockInCsv(csv, SkinRedeemStore.SKIN_OCEAN_FERRIS);
        Set<String> unlocked = SkinRedeemStore.parseUnlocked("removed_skin_a, " + csv + ", removed_skin_b");
        check("parser retains valid ocean_ferris & drops unknown IDs",
                unlocked.size() == 1 && unlocked.contains(SkinRedeemStore.SKIN_OCEAN_FERRIS));
        check("ferris label present",
                SkinRedeemStore.labelFor(SkinRedeemStore.SKIN_OCEAN_FERRIS) != null
                        && !SkinRedeemStore.labelFor(SkinRedeemStore.SKIN_OCEAN_FERRIS).isEmpty());

        // 2. Keystroke sound registry & default silent state
        check("empty/invalid sound codes rejected",
                !KeySoundStore.isValidRedeemCode(null)
                        && !KeySoundStore.isValidRedeemCode("")
                        && !KeySoundStore.isValidRedeemCode("invalid_sound_code_000"));
        check("3 sound packs registered (none + 2)", KeySoundStore.SOUND_IDS.length == 3);
        check("default index 0 is silent none", KeySoundStore.SOUND_NONE.equals(KeySoundStore.SOUND_IDS[0]));
        check("unknown sound id rejected", !KeySoundStore.isValidSoundId("unknown_pack"));
        check("crisp sound labeled 清脆音",
                KeySoundStore.labelFor(KeySoundStore.SOUND_MECHANICAL).contains("清脆音"));

        // 3. 44.1 kHz Studio DSP PCM synthesizer quality checks
        check("44.1 kHz sample rate", KeySoundStore.SAMPLE_RATE == 44100);
        checkWav("bubble", KeySoundStore.synthesizeBubbleWav(), 3000, 5000);
        checkWav("crisp normal", KeySoundStore.synthesizeMechanicalWav(false), 2500, 4500);
        checkWav("crisp deep", KeySoundStore.synthesizeMechanicalWav(true), 2500, 4500);

        // 4. Source audits: intro-page isolation, true 3D Taubin heart, audio engine invariants
        if (args.length >= 1) {
            File root = new File(args[0]);
            String setup = new String(Files.readAllBytes(
                    new File(root, "app/src/main/java/com/minime/ime/SetupActivity.java").toPath()), StandardCharsets.UTF_8);
            String intro = new String(Files.readAllBytes(
                    new File(root, "app/src/main/java/com/minime/ime/IntroFeatureCards.java").toPath()), StandardCharsets.UTF_8);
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
