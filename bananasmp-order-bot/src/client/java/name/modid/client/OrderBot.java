package name.modid.client;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import name.modid.client.mixin.SignAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.block.ShulkerBoxBlock;

public class OrderBot {
	// Timings in ticks (20 = 1 second). Raise these if the server lags.
	private static final int CLICK_DELAY = 4;
	private static final int MENU_DELAY = 12;
	private static final int TIMEOUT = 200;

	private static final Pattern PRICE = Pattern.compile("Price:\\s*\\$([\\d.,]+[KMB]?)", Pattern.CASE_INSENSITIVE);
	private static final Pattern DELIVERED = Pattern.compile("Delivered:\\s*([\\d.,]+[KMB]?)\\s*/\\s*([\\d.,]+[KMB]?)", Pattern.CASE_INSENSITIVE);
	private static final Pattern PAGE = Pattern.compile("\\[(\\d+)/(\\d+)]");

	private enum State { THROW, WAIT, SEARCH, SCAN, GOTO, DELIVER, CONFIRM, SETTLE }

	public boolean running;
	private State state;
	private Screen lastScreen;
	private Item target;
	private int delay, idle, failures, lastCount, stableTicks;
	private int bestPage, bestSlot;
	private double bestPrice, bestLeft;

	public void start() {
		running = true;
		failures = 0;
		lastScreen = null;
		go(State.THROW);
		message("Order bot ON (K to stop)");
	}

	public void stop(String reason) {
		running = false;
		message("Order bot: " + reason);
	}

	private void message(String text) {
		LocalPlayer p = Minecraft.getInstance().player;
		if (p != null) p.sendOverlayMessage(Component.literal(text));
	}

	private void go(State next) {
		state = next;
		idle = 0;
		delay = CLICK_DELAY;
	}

	public void tick(Minecraft client) {
		if (!running) return;
		LocalPlayer player = client.player;
		if (player == null || client.gameMode == null || !player.isAlive()) {
			running = false;
			return;
		}

		Screen screen = client.gui.screen();
		if (screen != lastScreen) {
			lastScreen = screen;
			delay = MENU_DELAY; // give the server time to fill the menu
		}
		if (delay > 0) {
			delay--;
			return;
		}

		if (state != State.WAIT && ++idle > TIMEOUT) {
			if (++failures >= 3) {
				stop("Stopped: a menu did not respond 3 times");
				return;
			}
			close(client, screen);
			go(State.THROW);
			return;
		}

		AbstractContainerMenu menu = screen instanceof AbstractContainerScreen<?> c ? c.getMenu() : null;
		String title = screen == null ? "" : screen.getTitle().getString();

		switch (state) {
			case THROW -> {
				if (screen != null) {
					close(client, screen);
					return;
				}
				for (int slot = 9; slot <= 44; slot++) {
					ItemStack stack = player.inventoryMenu.getSlot(slot).getItem();
					if (isShulker(stack) && isEmptyBox(stack)) {
						// button 1 = throw the whole stack, in the direction you are facing
						client.gameMode.handleContainerInput(player.inventoryMenu.containerId, slot, 1, ContainerInput.THROW, player);
						delay = CLICK_DELAY;
						idle = 0;
						return;
					}
				}
				lastCount = 0;
				stableTicks = 0;
				go(State.WAIT);
			}
			case WAIT -> {
				// Stand where the shulkers arrive. Deliver once no new one has come in for 2 seconds.
				int count = 0;
				for (int slot = 9; slot <= 44; slot++) {
					ItemStack stack = player.inventoryMenu.getSlot(slot).getItem();
					Item content = boxContent(stack);
					if (content == null) continue;
					if (count == 0) target = content;
					if (content == target) count++;
				}
				stableTicks = count == lastCount ? stableTicks + 1 : 0;
				lastCount = count;
				if (count > 0 && stableTicks >= 40 && screen == null) {
					bestSlot = -1;
					bestPrice = 0;
					bestLeft = 0;
					player.connection.sendCommand("order");
					go(State.SEARCH);
				}
			}
			case SEARCH -> {
				if (screen instanceof AbstractSignEditScreen) {
					((SignAccessor) screen).bananasmp$messages()[0] = new ItemStack(target).getHoverName().getString();
					screen.onClose();
					go(State.SCAN);
				} else if (menu != null && title.contains("Main Menu")) {
					int search = findByName(menu, "search");
					if (search >= 0) click(client, menu, search, ContainerInput.PICKUP);
				}
			}
			case SCAN -> {
				if (menu == null || !title.contains("Main Menu")) return;
				int page = page(title, 1);
				for (int i = 0; i < menu.slots.size() - 45; i++) {
					ItemStack stack = menu.getSlot(i).getItem();
					if (!stack.is(target)) continue;
					String lore = lore(stack);
					Matcher price = PRICE.matcher(lore);
					Matcher done = DELIVERED.matcher(lore);
					if (!price.find() || !done.find()) continue;
					double each = number(price.group(1));
					double left = number(done.group(2)) - number(done.group(1));
					// highest price first, then the biggest remaining amount
					if (left > 0 && (each > bestPrice || (each == bestPrice && left > bestLeft))) {
						bestPrice = each;
						bestLeft = left;
						bestPage = page;
						bestSlot = i;
					}
				}
				int next = findByName(menu, "next");
				if (page < page(title, 2) && next >= 0) {
					click(client, menu, next, ContainerInput.PICKUP);
					idle = 0;
				} else if (bestSlot >= 0) {
					go(State.GOTO);
				}
			}
			case GOTO -> {
				if (menu == null || !title.contains("Main Menu")) return;
				if (page(title, 1) > bestPage) {
					int back = findByName(menu, "previous");
					if (back < 0) back = findByName(menu, "back");
					if (back >= 0) click(client, menu, back, ContainerInput.PICKUP);
				} else if (menu.getSlot(bestSlot).getItem().is(target)) {
					click(client, menu, bestSlot, ContainerInput.PICKUP);
					message("Delivering at $" + bestPrice + " each");
					go(State.DELIVER);
				}
			}
			case DELIVER -> {
				if (menu == null || !title.contains("Deliver Items")) return;
				int top = menu.slots.size() - 36;
				boolean space = false;
				for (int i = 0; i < top; i++) space |= menu.getSlot(i).getItem().isEmpty();
				if (space) {
					for (int i = top; i < menu.slots.size(); i++) {
						if (boxContent(menu.getSlot(i).getItem()) == target) {
							click(client, menu, i, ContainerInput.QUICK_MOVE);
							idle = 0;
							return;
						}
					}
				}
				player.closeContainer(); // closing the menu brings up Confirm Delivery
				go(State.CONFIRM);
			}
			case CONFIRM -> {
				if (menu == null || !title.contains("Confirm")) return;
				for (int i = 0; i < menu.slots.size() - 36; i++) {
					String id = BuiltInRegistries.ITEM.getKey(menu.getSlot(i).getItem().getItem()).getPath();
					if (id.startsWith("lime_") || id.startsWith("green_")) {
						click(client, menu, i, ContainerInput.PICKUP);
						failures = 0;
						go(State.SETTLE);
						return;
					}
				}
			}
			case SETTLE -> {
				if (idle >= 30) go(State.THROW); // wait for the empty boxes to come back
			}
		}
	}

	private void click(Minecraft client, AbstractContainerMenu menu, int slot, ContainerInput type) {
		client.gameMode.handleContainerInput(menu.containerId, slot, 0, type, client.player);
		delay = CLICK_DELAY;
	}

	private void close(Minecraft client, Screen screen) {
		if (screen instanceof AbstractContainerScreen<?>) client.player.closeContainer();
		else if (screen != null) screen.onClose();
		delay = MENU_DELAY;
	}

	private static boolean isShulker(ItemStack stack) {
		return stack.getItem() instanceof BlockItem block && block.getBlock() instanceof ShulkerBoxBlock;
	}

	private static boolean isEmptyBox(ItemStack stack) {
		ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
		return contents == null || contents.nonEmptyItemCopyStream().findAny().isEmpty();
	}

	/** The single item type inside a shulker box, or null if empty, mixed or not a shulker. */
	private static Item boxContent(ItemStack stack) {
		if (!isShulker(stack) || isEmptyBox(stack)) return null;
		var items = stack.get(DataComponents.CONTAINER).nonEmptyItemCopyStream().map(ItemStack::getItem).distinct().toList();
		return items.size() == 1 ? items.get(0) : null;
	}

	/** Searches the bottom row of buttons. */
	private static int findByName(AbstractContainerMenu menu, String word) {
		int top = menu.slots.size() - 36;
		for (int i = Math.max(0, top - 9); i < top; i++) {
			if (menu.getSlot(i).getItem().getHoverName().getString().toLowerCase(Locale.ROOT).contains(word)) return i;
		}
		return -1;
	}

	private static String lore(ItemStack stack) {
		ItemLore lore = stack.get(DataComponents.LORE);
		if (lore == null) return "";
		StringBuilder out = new StringBuilder();
		for (Component line : lore.lines()) out.append(line.getString()).append('\n');
		return out.toString();
	}

	private static int page(String title, int group) {
		Matcher m = PAGE.matcher(title);
		return m.find() ? Integer.parseInt(m.group(group)) : 1;
	}

	private static double number(String s) {
		s = s.replace(",", "").toUpperCase(Locale.ROOT);
		double scale = s.endsWith("K") ? 1e3 : s.endsWith("M") ? 1e6 : s.endsWith("B") ? 1e9 : 1;
		if (scale > 1) s = s.substring(0, s.length() - 1);
		return Double.parseDouble(s) * scale;
	}
}
