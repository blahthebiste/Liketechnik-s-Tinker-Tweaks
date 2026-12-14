package liketechnik.tinkertweaks;

import liketechnik.tinkertweaks.capability.CapabilityDamageXp;
import liketechnik.tinkertweaks.config.Config;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import slimeknights.tconstruct.library.entity.EntityProjectileBase;
import slimeknights.tconstruct.library.events.TinkerToolEvent;
import slimeknights.tconstruct.library.modifiers.*;
import slimeknights.tconstruct.library.tinkering.TinkersItem;
import slimeknights.tconstruct.library.tools.ProjectileLauncherNBT;
import slimeknights.tconstruct.library.tools.ranged.BowCore;
import slimeknights.tconstruct.library.utils.TagUtil;
import slimeknights.tconstruct.library.tools.ToolNBT;
import slimeknights.tconstruct.library.utils.Tags;
import slimeknights.tconstruct.library.utils.TinkerUtil;
import slimeknights.tconstruct.library.utils.ToolBuilder;
import slimeknights.tconstruct.library.utils.ToolHelper;
import slimeknights.tconstruct.tools.melee.TinkerMeleeWeapons;

import java.util.List;
import java.util.Objects;
import java.util.*;

public class ModToolLeveling extends ProjectileModifierTrait {
    private static String traitID = "tinkertweaks";

    // Captures the actual damage dealt by a projectile between the ammo's melee afterHit and the projectile afterHit.
    private static final ThreadLocal<Entity> lastHitTarget = new ThreadLocal<>();
    private static final ThreadLocal<Float> lastHitDamage = new ThreadLocal<>();

    public ModToolLeveling() {
        super(traitID, 0xffffff);

        aspects.clear();
        addAspects(new ModifierAspect.DataAspect(this));

        MinecraftForge.EVENT_BUS.register(this);
    }

    @Override
    public boolean isHidden() {
        return true;
    }

    @Override
    public boolean canApplyCustom(ItemStack stack) {
        return true;
    }

    @Override
    public void applyEffect(NBTTagCompound rootCompound, NBTTagCompound modifierTag) {
        super.applyEffect(rootCompound, modifierTag);

        ToolLevelNBT data = getLevelData(modifierTag);

        // apply bonus modifiers
        NBTTagCompound toolTag = TagUtil.getToolTag(rootCompound);
        int modifiers = toolTag.getInteger(Tags.FREE_MODIFIERS) + data.bonusModifiers;
        toolTag.setInteger(Tags.FREE_MODIFIERS, Math.max(0, modifiers));
        TagUtil.setToolTag(rootCompound, toolTag);

        // apply bonus stats on top of the original stats, keeping modifier/trait effects intact
        if (Config.addBonusStatsOnLevelup() && data.level > 0) {
            applyBonusStats(rootCompound, data.level);
        }
    }

    private static void applyBonusStats(NBTTagCompound rootCompound, int level) {
        Map<String, Float> statsMap = Config.statBonusValues();
        ToolNBT original = TagUtil.getOriginalToolStats(rootCompound);
        ToolNBT stats = TagUtil.getToolStats(rootCompound);

        float durabilityMultiplier = (float) Math.pow(statsMap.get("durabilityMultiplier"), level);
        stats.durability += Math.round(original.durability * (durabilityMultiplier - 1f));

        float attackSpeedMultiplier = (float) Math.pow(statsMap.get("attackSpeedMultiplier"), level);
        stats.attackSpeedMultiplier += original.attackSpeedMultiplier * (attackSpeedMultiplier - 1f);

        stats.speed += statsMap.get("miningSpeedBonus") * level;
        stats.attack += statsMap.get("damageBonus") * level;

        NBTTagCompound statsCompound = stats.get();

        // Bows and crossbows store draw speed (DRAWSPEED) and projectile speed/range (RANGE) separately
        ProjectileLauncherNBT originalLauncher = new ProjectileLauncherNBT(TagUtil.getTagSafe(rootCompound, Tags.TOOL_DATA_ORIG));
        if (originalLauncher.drawSpeed > 0f || originalLauncher.range > 0f) {
            statsCompound.setFloat(Tags.DRAWSPEED,
                statsCompound.getFloat(Tags.DRAWSPEED) + statsMap.get("drawSpeedBonus") * level);
            statsCompound.setFloat(Tags.RANGE,
                statsCompound.getFloat(Tags.RANGE) + statsMap.get("projectileSpeedBonus") * level);
        }

        TagUtil.setToolTag(rootCompound, statsCompound);
    }

    /* Actions that award XP */

    @Override
    public void afterBlockBreak(ItemStack tool, World world, IBlockState state, BlockPos pos, EntityLivingBase player, boolean wasEffective) {
        if (!world.isRemote && wasEffective && player instanceof EntityPlayer) {
            addXp(tool, 1, (EntityPlayer) player);
        }
    }

    @Override
    public void afterHit(ItemStack tool, EntityLivingBase player, EntityLivingBase target, float damageDealt, boolean wasCritical, boolean wasHit) {
        lastHitTarget.remove();
        lastHitDamage.remove();
        if (!target.getEntityWorld().isRemote && wasHit && player instanceof EntityPlayer) {
            lastHitTarget.set(target);
            lastHitDamage.set(damageDealt);
            // if we killed it the event for distributing xp was already fired and we just do it manually here
            EntityPlayer entityPlayer = (EntityPlayer) player;
            if (!target.isEntityAlive()) {
                addXp(tool, Math.round(damageDealt), entityPlayer);
            } else if (target.hasCapability(CapabilityDamageXp.CAPABILITY, null)) {
                target.getCapability(CapabilityDamageXp.CAPABILITY, null).addDamageFromTool(damageDealt, tool, entityPlayer);
            }
        }
    }

    @Override
    public void onBlock(ItemStack tool, EntityPlayer player, LivingHurtEvent event) {
        if (player != null && !player.world.isRemote && player.getActiveItemStack() == tool) {
            int xp = Math.round(event.getAmount());
            addXp(tool, xp, player);
        }
    }

    @SubscribeEvent
    public void onMattock(TinkerToolEvent.OnMattockHoe event) {
        if (event.player != null && !event.world.isRemote) {
            addXp(event.itemStack, 1, event.player);
        }
    }

    @SubscribeEvent
    public void onScythe(TinkerToolEvent.OnScytheHarvest event) {
        if (event.player != null && !event.world.isRemote && !event.isCanceled()) {
            addXp(event.itemStack, 1, event.player);
        }
    }

    @SubscribeEvent
    public void onPath(TinkerToolEvent.OnShovelMakePath event) {
        if (event.player != null && !event.world.isRemote) {
            addXp(event.itemStack, 1, event.player);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onLivingHurt(LivingAttackEvent event) {
        // if it's cancelled it got handled by the battlesign (or something else. but it's a prerequisite.)
        if (!event.isCanceled()) {
            return;
        }
        if (event.getSource().isUnblockable() || !event.getSource().isProjectile() || event.getSource().getTrueSource() == null) {
            return;
        }
        // hit entity is a player?
        if (!(event.getEntity() instanceof EntityPlayer)) {
            return;
        }
        EntityPlayer player = (EntityPlayer) event.getEntity();
        if (player.world.isRemote) {
            return;
        }
        // needs to be blocking with a battlesign
        if (!player.isActiveItemStackBlocking() || player.getActiveItemStack().getItem() != TinkerMeleeWeapons.battleSign) {
            return;
        }
        // broken battlesign.
        if (ToolHelper.isBroken(player.getActiveItemStack())) {
            return;
        }

        // at this point we duplicated all the logic if the battlesign should reflect a projectile.. bleh.
        int xp = Math.max(1, Math.round(event.getAmount()));
        addXp(player.getActiveItemStack(), xp, player);
    }

    /* XP Handling */

    public void addXp(ItemStack tool, int amount, EntityPlayer player) {
        NBTTagList tagList = TagUtil.getModifiersTagList(tool);
        int index = TinkerUtil.getIndexInCompoundList(tagList, identifier);
        if (index < 0) {
            // tool does not have the leveling modifier (e.g. crafted before the mod was installed)
            return;
        }
        NBTTagCompound modifierTag = tagList.getCompoundTagAt(index);
        IModifier modifier = null;
        ToolLevelNBT data = getLevelData(modifierTag);
        // clamp xp to avoid integer overflow when large amounts are granted
        if (amount > 0) {
            long newXp = (long) data.xp + amount;
            data.xp = newXp > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) newXp;
        } else if (amount < 0 && data.xp + amount >= 0) {
            data.xp += amount;
        }

        // is max level?
        if (!Config.canLevelUp(data.level)) {
            return;
        }

        int xpForLevelup = getXpForLevelup(data.level, tool);

        boolean leveledUp = false;
        // check for levelup
        if (data.xp >= xpForLevelup) {
            data.xp = 0; // Do not carry over extra XP; max 1 levelup per instance of XP gain
            data.level++;
            leveledUp = true;

            // deterministic bonus slot: exactly one per levelup
            if (Config.addModifierSlotOnLevelup()) {
                data.bonusModifiers++;
            }

            if (Config.addRandomModifierOnLevelup()) {
                modifier = applyRandomModifier(tool, data);
            }
        }
        data.write(modifierTag);
        TagUtil.setModifiersTagList(tool, tagList);
        if (leveledUp) {
            this.apply(tool);
            try {
                NBTTagCompound rootTag = TagUtil.getTagSafe(tool);
                ToolBuilder.rebuildTool(rootTag, (TinkersItem) tool.getItem());
                tool.setTagCompound(rootTag);
            } catch (TinkerGuiException e) {
                // this should never happen
                e.printStackTrace();
            }
            if (!player.world.isRemote) {
                LiketechniksTinkerTweaks.proxy.playLevelupDing(player);
                LiketechniksTinkerTweaks.proxy.sendLevelUpMessage(data.level, tool, player);
                // add extra message for the modifier
                if (modifier != null) LiketechniksTinkerTweaks.proxy.sendModifierMessage(modifier, tool, player);
                if (Config.addBonusStatsOnLevelup())
                    LiketechniksTinkerTweaks.proxy.sendStatsUpMessage(data.level, tool, player);
            }
        }
    }

    private IModifier applyRandomModifier(ItemStack tool, ToolLevelNBT data) {
        List<IModifier> candidates = new ArrayList<>(Config.getModifiers(tool.getItem()));
        while (!candidates.isEmpty()) {
            int modifierIndex = random.nextInt(candidates.size());
            IModifier modifier = candidates.remove(modifierIndex);
            if (modifier == null) {
                continue;
            }

            int freeModifiers = ToolHelper.getFreeModifiers(tool);
            try {
                if (!modifier.canApply(tool, tool)) {
                    continue;
                }
                applyModifierLevel(modifier, tool);
            } catch (TinkerGuiException e) {
                continue;
            }

            // randomly granted modifiers are free: refund any slots the application consumed
            data.bonusModifiers += freeModifiers - ToolHelper.getFreeModifiers(tool);
            return modifier;
        }
        return null;
    }

    private void applyModifierLevel(IModifier modifier, ItemStack tool) {
        modifier.apply(tool);
        // Count-based modifiers (MultiAspect, e.g. Luck/Fortune, Haste, Sharpness) only add one count per apply.
        // Keep applying until the current level is full so a random grant yields a whole level.
        int guard = 10000;
        while (guard-- > 0) {
            ModifierNBT.IntegerNBT modifierData = ModifierNBT.readInteger(
                TinkerUtil.getModifierTag(tool, modifier.getIdentifier()));
            if (modifierData.max <= 0 || modifierData.current >= modifierData.max) {
                break;
            }
            try {
                if (!modifier.canApply(tool, tool)) {
                    break;
                }
            } catch (TinkerGuiException e) {
                break;
            }
            modifier.apply(tool);
        }
    }

    public int getXpForLevelup(int level, ItemStack tool) {
        double threshold = Config.getBaseXpForTool(tool.getItem());
        double multiplier = Config.getLevelMultiplier();
        if (multiplier <= 0) {
            multiplier = 1;
        }
        for (int i = 1; i < level; i++) {
            threshold *= multiplier;
            if (threshold >= Integer.MAX_VALUE) {
                return Integer.MAX_VALUE;
            }
        }
        return Math.max(1, (int) threshold);
    }

    private ToolLevelNBT getLevelData(ItemStack itemStack) {
        return getLevelData(TinkerUtil.getModifierTag(itemStack, getModifierIdentifier()));
    }

    private static ToolLevelNBT getLevelData(NBTTagCompound modifierNBT) {
        return new ToolLevelNBT(modifierNBT);
    }

    @Override
    public void afterHit(EntityProjectileBase projectile, World world, ItemStack ammoStack, EntityLivingBase attacker, Entity target, double impactSpeed) {
        Entity hitTarget = lastHitTarget.get();
        Float hitDamage = lastHitDamage.get();
        lastHitTarget.remove();
        lastHitDamage.remove();

        if (world == null || world.isRemote || !(attacker instanceof EntityPlayer)) {
            return;
        }
        ItemStack launcher = projectile.tinkerProjectile.getLaunchingStack();
        if (launcher.isEmpty() || !(launcher.getItem() instanceof BowCore)) {
            return;
        }
        EntityPlayer player = (EntityPlayer) attacker;

        if (hitDamage == null || hitTarget != target) {
            // fallback to the old draw-time based xp if the damage data is unavailable
            if (impactSpeed > 0.4f) {
                double drawTime = ((BowCore) launcher.getItem()).getDrawTime();
                double drawSpeed = ProjectileLauncherNBT.from(launcher).drawSpeed;
                double drawTimeInSeconds = 1d / (20d * drawSpeed / drawTime);
                // we award 5 xp per 1s draw time
                int xp = MathHelper.ceil(5d * drawTimeInSeconds);
                this.addXp(launcher, xp, player);
            }
            return;
        }

        float damageDealt = hitDamage;
        if (target instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) target;
            if (!living.isEntityAlive()) {
                this.addXp(launcher, Math.round(damageDealt), player);
            } else if (living.hasCapability(CapabilityDamageXp.CAPABILITY, null)) {
                living.getCapability(CapabilityDamageXp.CAPABILITY, null).addDamageFromTool(damageDealt, launcher, player);
            }
        } else if (damageDealt > 0) {
            this.addXp(launcher, Math.round(damageDealt), player);
        }
    }
}
