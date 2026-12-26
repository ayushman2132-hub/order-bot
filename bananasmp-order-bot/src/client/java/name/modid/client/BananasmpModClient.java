package name.modid.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.minecraft.client.KeyMapping;

public class BananasmpModClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		OrderBot bot = new OrderBot();
		KeyMapping toggle = KeyMappingHelper.registerKeyMapping(
				new KeyMapping("key.bananasmp-mod.toggle", InputConstants.KEY_K, KeyMapping.Category.MISC));

		// Lets K stop the bot while a menu or sign is open
		ScreenEvents.BEFORE_INIT.register((client, screen, w, h) ->
				ScreenKeyboardEvents.allowKeyPress(screen).register((s, event) -> {
					if (bot.running && toggle.matches(event)) {
						bot.stop("Stopped");
						return false;
					}
					return true;
				}));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (toggle.consumeClick()) {
				if (bot.running) bot.stop("Stopped");
				else bot.start();
			}
			bot.tick(client);
		});
	}
}
