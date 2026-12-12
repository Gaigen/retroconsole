package com.retroconsole.network;
import com.google.gson.JsonParser;
import com.retroconsole.bridge.LibretroBridge;
import com.retroconsole.bridge.LibretroCore;
import com.retroconsole.config.CoreOptionView;
import com.retroconsole.platform.OsUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.Arrays;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
@EnabledIfSystemProperty(named="retroconsole.testCore",matches=".+")
class NativeBridgeTest {
 @Test
 void coreOptionsApplyAtLaunchAndFallBackToDefaults(@TempDir Path temp) throws Exception {
  Path binary = Path.of(System.getProperty("retroconsole.testCore"));
  String binaryName = binary.getFileName().toString();
  String configName = binaryName.substring(0, binaryName.lastIndexOf('.')) + ".json";
  Path options = Files.createDirectory(temp.resolve("core-options"));
  Path config = options.resolve(configName);
  Path rom = Files.write(temp.resolve("fixture.bin"), new byte[]{0});

  Files.writeString(config, """
      {"fixture_color":"blue","fixture_scale":"2x","fixture_unknown":"enabled"}
      """);
  assertLaunchOptions(binary, rom, options, 2, 2);
  Path catalogPath = options.resolve("available").resolve(configName);
  var catalog = JsonParser.parseString(Files.readString(catalogPath)).getAsJsonObject();
  var scale = catalog.getAsJsonObject("fixture_scale");
  assertEquals("Frame scale", scale.get("description").getAsString());
  assertEquals("1x", scale.get("defaultValue").getAsString());
  assertEquals("2x", scale.get("effectiveValue").getAsString());
  assertEquals("2x", scale.getAsJsonArray("values").get(1).getAsString());
  assertFalse(catalog.has("fixture_unknown"));

  Files.writeString(config, """
      {"fixture_color":"invalid","fixture_scale":2}
      """);
  int legacyFallback = OsUtil.isLinux() ? 3 : 1;
  assertLaunchOptions(binary, rom, options, legacyFallback, 1);
  Files.writeString(config, "{");
  assertLaunchOptions(binary, rom, options, legacyFallback, 1);
  assertEquals("{", Files.readString(config));
 }

 private static void assertLaunchOptions(Path binary, Path rom, Path options, int color, int scale) throws Exception {
  String directory = rom.getParent().toString();
  try (LibretroCore core = LibretroCore.load(binary, directory, directory, options)) {
   assertTrue(core.loadGame(rom));
   byte[] ram = core.getSaveRam();
   assertEquals(color, ram[2]);
   assertEquals(scale, ram[3]);
   assertEquals(0, ram[4]);
  }
 }

 @Test
 void controllerTypesApplyOnlyToTheAdvertisedPort(@TempDir Path temp) throws Exception {
  Path binary = Path.of(System.getProperty("retroconsole.testCore"));
  String binaryName = binary.getFileName().toString();
  String configName = binaryName.substring(0, binaryName.lastIndexOf('.')) + ".json";
  Path options = temp.resolve("core-options");
  Path settings = Files.createDirectories(options.resolve("controllers")).resolve(configName);
  Path catalogPath = options.resolve("available/controllers").resolve(configName);
  Path rom = Files.write(temp.resolve("fixture.bin"), new byte[]{0});

  assertLaunchControllers(binary, rom, options, 1, 1);
  Files.writeString(settings, """
      {"1":257,"2":513}
      """);
  assertLaunchControllers(binary, rom, options, 257, 513);
  var catalog = JsonParser.parseString(Files.readString(catalogPath)).getAsJsonObject();
  var first = catalog.getAsJsonObject("1");
  assertEquals(257, first.get("effectiveDevice").getAsInt());
  var firstDevice = first.getAsJsonArray("devices").get(1).getAsJsonObject();
  assertEquals(257, firstDevice.get("id").getAsInt());
  assertEquals("Fixture Analog Pad", firstDevice.get("description").getAsString());
  assertEquals(513, catalog.getAsJsonObject("2").get("effectiveDevice").getAsInt());

  Files.writeString(settings, """
      {"1":513,"2":513,"3":257}
      """);
  assertLaunchControllers(binary, rom, options, 1, 513);
  Files.writeString(settings, """
      {"1":"257","2":513.5}
      """);
  assertLaunchControllers(binary, rom, options, 1, 1);
 }

 private static void assertLaunchControllers(Path binary, Path rom, Path options, int portOne, int portTwo)
         throws Exception {
  String directory = rom.getParent().toString();
  try (LibretroCore core = LibretroCore.load(binary, directory, directory, options)) {
   assertTrue(core.loadGame(rom));
   core.setButton(0, true);
   core.runFrame();
   ByteBuffer ram = ByteBuffer.wrap(core.getSaveRam()).order(ByteOrder.nativeOrder());
   assertEquals(1, ram.get(0));
   assertEquals(portOne, ram.getInt(8));
   assertEquals(portTwo, ram.getInt(12));
  }
 }

 @Test
 void nativeTriggerPressureAndDigitalFallbackAreIndependent(@TempDir Path temp) throws Exception {
  Path binary = Path.of(System.getProperty("retroconsole.testCore"));
  Path rom = Files.write(temp.resolve("fixture.bin"), new byte[]{0});
  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString())) {
   assertTrue(core.loadGame(rom));
   core.setGamepadTriggers(1, (short) 16000, (short) 25000, 1);
   core.runFrame();
   ByteBuffer state = ByteBuffer.wrap(core.getSaveRam()).order(ByteOrder.nativeOrder());
   assertEquals(0, state.getShort(16));
   assertEquals(16000, state.getShort(20));
   assertEquals(25000, state.getShort(22));
   assertEquals(1 << LibretroBridge.RETRO_DEVICE_ID_JOYPAD_L2, state.getShort(26));
   assertEquals(1, state.get(29));

   core.setButton(1, LibretroBridge.RETRO_DEVICE_ID_JOYPAD_L, true);
   core.setGamepadTriggers(1, (short) 0, (short) 0, 0);
   core.runFrame();
   state = ByteBuffer.wrap(core.getSaveRam()).order(ByteOrder.nativeOrder());
   assertEquals(32767, state.getShort(20));
   assertEquals(0, state.getShort(22));
   assertEquals(1, state.get(29));

   core.setButton(1, LibretroBridge.RETRO_DEVICE_ID_JOYPAD_L, false);
   core.runFrame();
   state = ByteBuffer.wrap(core.getSaveRam()).order(ByteOrder.nativeOrder());
   assertEquals(0, state.getShort(20));
   assertEquals(0, state.getShort(26));
   assertEquals(0, state.get(29));
  }
 }

 @Test
 void importsRetroArchOptionsBeforeCoreInit(@TempDir Path temp) throws Exception {
  Path binary = Path.of(System.getProperty("retroconsole.testCore"));
  String id = binary.getFileName().toString().replaceFirst("\\.[^.]+$", "");
  Path options = Files.createDirectory(temp.resolve("core-options"));
  Path gameOptions = Files.createDirectory(options.resolve(id)).resolve("fixture.opt");
  Path rom = Files.write(temp.resolve("fixture.bin"), new byte[]{0});
  Files.writeString(options.resolve(id + ".opt"), "\uFEFFfixture_color = \"blue\" # trailing comment\nfixture_scale = 2x\n");

  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString(), options, rom)) {
   assertTrue(core.loadGame(rom));
   byte[] ram = core.getSaveRam();
   assertEquals(2, ram[2]);
   assertEquals(2, ram[3]);
   assertEquals(1, ram[7]);
  }

  Files.writeString(gameOptions, "fixture_color = \"red\"\nfixture_scale = \"invalid\"\n");
  Files.writeString(options.resolve(id + ".json"), "{\"fixture_color\":\"green\"}");
  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString(), options, rom)) {
   assertTrue(core.loadGame(rom));
   byte[] ram = core.getSaveRam();
   assertEquals(3, ram[2]);
   assertEquals(1, ram[3]);
   assertEquals(0, ram[7]);
  }
 }

 @Test
 void importsGameRemapsForButtonsAxesAndPortTypes(@TempDir Path temp) throws Exception {
  Path binary = Path.of(System.getProperty("retroconsole.testCore"));
  String id = binary.getFileName().toString().replaceFirst("\\.[^.]+$", "");
  Path options = Files.createDirectory(temp.resolve("core-options"));
  Path remaps = Files.createDirectory(options.resolve("remaps"));
  Path gameRemap = Files.createDirectory(remaps.resolve(id)).resolve("fixture.rmp");
  Path rom = Files.write(temp.resolve("fixture.bin"), new byte[]{0});
  Files.writeString(remaps.resolve(id + ".rmp"), """
          input_libretro_device_p1 = "257"
          input_player1_btn_b = "1"
          """);
  Files.writeString(gameRemap, """
          input_libretro_device_p2 = "513"
          input_player1_btn_b = "8"
          input_player1_btn_y = "-1"
          input_player1_stk_r_y- = "16"
          """);
  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString(), options, rom)) {
   assertTrue(core.loadGame(rom));
   core.setButton(LibretroBridge.RETRO_DEVICE_ID_JOYPAD_B, true);
   core.setButton(LibretroBridge.RETRO_DEVICE_ID_JOYPAD_Y, true);
   core.setAnalog(1, 1, (short) -12000);
   core.runFrame();
   ByteBuffer state = ByteBuffer.wrap(core.getSaveRam()).order(ByteOrder.nativeOrder());
   assertEquals(0, state.get(0));
   assertEquals(1, state.getInt(8));
   assertEquals(513, state.getInt(12));
   assertEquals(1 << LibretroBridge.RETRO_DEVICE_ID_JOYPAD_A, state.getShort(24));
   assertEquals(12000, state.getShort(30));
   assertEquals(0, state.getShort(32));
  }

  Path other = Files.write(temp.resolve("other.bin"), new byte[]{0});
  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString(), options, other)) {
   assertTrue(core.loadGame(other));
   core.setButton(LibretroBridge.RETRO_DEVICE_ID_JOYPAD_B, true);
   core.runFrame();
   ByteBuffer state = ByteBuffer.wrap(core.getSaveRam()).order(ByteOrder.nativeOrder());
   assertEquals(257, state.getInt(8));
   assertEquals(1, state.getInt(12));
   assertEquals(1 << LibretroBridge.RETRO_DEVICE_ID_JOYPAD_Y, state.getShort(24));
  }
 }

 @Test
 void coreOptionMenuKeepsRunningValueAndPersistsOnlyValidatedChanges(@TempDir Path temp) throws Exception {
  Path binary = Path.of(System.getProperty("retroconsole.testCore"));
  String id = binary.getFileName().toString().replaceFirst("\\.[^.]+$", "");
  Path options = Files.createDirectory(temp.resolve("core-options"));
  Path json = options.resolve(id + ".json");
  Files.writeString(options.resolve(id + ".opt"), "fixture_scale = \"2x\"\n");
  Files.writeString(json, "{\"fixture_color\":\"blue\"}");
  Path rom = Files.write(temp.resolve("fixture.bin"), new byte[]{0});
  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString(), options, rom)) {
   assertTrue(core.loadGame(rom));
   var results = core.coreOptionMenu("FRAME SCALE", 0, null).options();
   assertEquals(1, results.size());
   assertEquals("fixture_scale", results.get(0).key());
   assertEquals(new CoreOptionView.Value("2x", CoreOptionView.Source.RETROARCH), results.get(0).running());
   assertTrue(results.get(0).choices().isEmpty());
   var details = core.coreOptionMenu("", 0, "fixture_scale").options().get(0);
   assertEquals(2, details.choices().size());
   assertEquals("Frame scale\nChoose the scale of the test picture.", details.description());

   var video = core.coreOptionMenu("", 0, null, CoreOptionView.Filter.VIDEO).options();
   assertEquals(List.of("fixture_internal_resolution", "fixture_scale"), video.stream().map(CoreOptionView::key).toList());
   assertEquals(new CoreOptionView.Value("native", "Original Size", CoreOptionView.Source.CORE_DEFAULT), video.get(0).running());
   var resolution = core.coreOptionMenu("", 0, "fixture_internal_resolution").options().get(0);
   assertEquals(new CoreOptionView.Choice("2x", "Double Size"), resolution.choices().get(1));
   assertFalse(core.saveCoreOption("fixture_internal_resolution", "Double Size", false));
   var audio = core.coreOptionMenu("latency", 0, null, CoreOptionView.Filter.AUDIO).options();
   assertEquals(List.of("fixture_latency"), audio.stream().map(CoreOptionView::key).toList());
   var changed = core.coreOptionMenu("", 0, null, CoreOptionView.Filter.CHANGED).options();
   assertEquals(List.of("fixture_color"), changed.stream().map(CoreOptionView::key).toList());

   assertFalse(core.saveCoreOption("fixture_scale", "unknown", false));
   assertTrue(core.saveCoreOption("fixture_scale", "1x", false));
   var pending = core.coreOptionMenu("", 0, "fixture_scale").options().get(0);
   assertEquals("2x", pending.running().text());
   assertEquals(new CoreOptionView.Value("1x", CoreOptionView.Source.RETROCONSOLE), pending.next());
   changed = core.coreOptionMenu("", 0, null, CoreOptionView.Filter.CHANGED).options();
   assertEquals(List.of("fixture_color", "fixture_scale"), changed.stream().map(CoreOptionView::key).toList());
   assertEquals("blue", JsonParser.parseString(Files.readString(json)).getAsJsonObject()
           .get("fixture_color").getAsString());
  }
  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString(), options, rom)) {
   assertTrue(core.loadGame(rom));
   assertEquals(1, core.getSaveRam()[3]);
   assertTrue(core.saveCoreOption("fixture_scale", "", true));
   var pending = core.coreOptionMenu("", 0, "fixture_scale").options().get(0);
   assertEquals(new CoreOptionView.Value("2x", CoreOptionView.Source.RETROARCH), pending.next());
   assertTrue(JsonParser.parseString(Files.readString(json)).getAsJsonObject().has("fixture_color"));
  }
 }

 @Test
 void controllerPortMenuPersistsSelectionsAndRestoresImportedDevice(@TempDir Path temp) throws Exception {
  Path binary = Path.of(System.getProperty("retroconsole.testCore"));
  String id = binary.getFileName().toString().replaceFirst("\\.[^.]+$", "");
  Path options = Files.createDirectory(temp.resolve("core-options"));
  Path remaps = Files.createDirectory(options.resolve("remaps"));
  Path config = Files.createDirectory(options.resolve("controllers")).resolve(id + ".json");
  Files.writeString(remaps.resolve(id + ".rmp"), "input_libretro_device_p1 = \"257\"\n");
  Files.writeString(config, "{\"2\":513}");
  Path rom = Files.write(temp.resolve("fixture.bin"), new byte[]{0});

  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString(), options, rom)) {
   assertTrue(core.loadGame(rom));
   var ports = core.controllerPortMenu(null).options();
   assertEquals(2, ports.size());
   assertEquals(new CoreOptionView.Value("Fixture Analog Pad (#257)", CoreOptionView.Source.RETROARCH),
           ports.get(0).running());
   assertEquals(CoreOptionView.Source.RETROCONSOLE, ports.get(1).running().source());
   assertTrue(ports.get(0).choices().isEmpty());
   assertTrue(core.controllerPortMenu("1").options().get(0).choices()
           .contains(new CoreOptionView.Choice("257", "Fixture Analog Pad (#257)")));

   assertFalse(core.saveControllerPort("1", "513", false));
   assertFalse(core.saveControllerPort("3", "257", false));
   assertTrue(core.saveControllerPort("1", "1", false));
   var port = core.controllerPortMenu("1").options().get(0);
   assertEquals(CoreOptionView.Source.RETROARCH, port.running().source());
   assertEquals(new CoreOptionView.Value("Joypad (#1)", CoreOptionView.Source.RETROCONSOLE), port.next());
   assertEquals(513, JsonParser.parseString(Files.readString(config)).getAsJsonObject().get("2").getAsInt());
  }

  try (LibretroCore core = LibretroCore.load(binary, temp.toString(), temp.toString(), options, rom)) {
   assertTrue(core.loadGame(rom));
   assertEquals(1, ByteBuffer.wrap(core.getSaveRam()).order(ByteOrder.nativeOrder()).getInt(8));
   assertTrue(core.saveControllerPort("1", "", true));
   var port = core.controllerPortMenu("1").options().get(0);
   assertEquals(new CoreOptionView.Value("Joypad (#1)", CoreOptionView.Source.RETROCONSOLE), port.running());
   assertEquals(new CoreOptionView.Value("Fixture Analog Pad (#257)", CoreOptionView.Source.RETROARCH), port.next());
   assertFalse(port.hasOverride());
   assertEquals(513, JsonParser.parseString(Files.readString(config)).getAsJsonObject().get("2").getAsInt());
  }
 }

 @Test void softwareVideoAudioInputAndSaveState() throws Exception {
  Path temp=Files.createTempDirectory("retroconsole-native-test");
  Path rom=temp.resolve("fixture.bin");Files.write(rom,new byte[]{0});
  try(LibretroCore core=LibretroCore.load(Path.of(System.getProperty("retroconsole.testCore")),temp.toString(),temp.toString())) {
   assertTrue(core.loadGame(rom));
   core.setButton(0,true);core.runFrame();assertEquals(2,core.getWidth());assertEquals(2,core.getHeight());
   int[] frame=new int[4];assertTrue(core.pollFrame(frame));assertTrue(Arrays.stream(frame).anyMatch(p->p!=0));
   short[] audio=new short[64];assertTrue(core.readAudio(audio)>0);assertTrue(audio[0]!=0);
   assertEquals(1,core.getSaveRam()[0]);
   byte[] state=core.serialize();assertNotNull(state);core.runFrame();assertFalse(Arrays.equals(state,core.serialize()));assertTrue(core.unserialize(state));assertArrayEquals(state,core.serialize());
   byte[] ram=core.getSaveRam();ram[1]=42;assertTrue(core.setSaveRam(ram));assertEquals(42,core.getSaveRam()[1]);
  }
 }
}
