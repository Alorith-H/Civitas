package com.civitas.entity;

import com.civitas.Civitas;
import com.civitas.city.BuildTask;
import com.civitas.city.ConstructionManager;
import com.civitas.city.SiteBoard;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.FetchPlanner;
import com.civitas.town.MarketManager;
import com.civitas.town.SitePlots;
import com.civitas.town.SupplyBoard;
import com.civitas.town.SupplyRequest;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import com.civitas.town.WorkRamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.Goal.Flag;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class CitizenGoal extends Goal {
   private final CitizenEntity citizen;
   private final Random random = new Random();
   private State state;
   private BlockPos target;
   private BlockPos targetBlock;
   private BlockPos sleepBed;
   private final Map<BlockPos, Long> avoidedStations = new HashMap<>();
   private BlockPos stationTarget;
   private BuildingInstance targetBuilding;
   private TownStructures.BuildTarget buildTarget;
   private BlockAction blockAction;
   private CitizenTools.Recipe craftRecipe;
   private BlockPos craftingTable;
   private String pendingBuildItem;
   private int pullCount;
   private boolean returningForSpace;
   private TownStorage.ContainerSlot siteTransfer;
   private List digBlocks;
   private List digStands;
   private int digIndex;
   private int digPairs;
   private BlockPos digTarget;
   private String digWhy = "-";
   public static String debugDig = "-";
   private final FetchPlanner fetchPlanner;
   private TownStorage.ContainerSlot fetchSource;
   private boolean eatFromMarket;
   private String eatItem;
   private boolean eatFromSite;
   private BuildingInstance eatSite;
   private int actionTicks;
   private int decisionCooldown;
   private String debugLast;
   private int travelTicks;
   private final TravelProgress progress;
   private int workCooldown;
   private int tripCount;
   private boolean triedSidestep;
   private Vec3 lastPosition;
   private double bestDistance;
   private int bestDistanceTick;
   private UUID supplyRequestId;
   private boolean supplyDeliverToWorkplace;
   private boolean deliverToSite;
   private boolean resolvingTool;
   private int breakProgress;
   private boolean breakForPlace;
   private boolean clearingBlock;
   private boolean openingPassage;
   private UUID pickupDropId;
   private UUID failedDropId;
   private long failedDropUntil;
   int scaffoldCount;
   /** Temporary dirt/cobble/scaffold/ladder pads placed for climb access; dug after use. */
   private long nextCleanupWalk;
   private BlockPos lastRampStand;
   private long rampWalkSince;
   private final RampSupply rampSupply = new RampSupply();
   private BlockPos plannedPad;
   private final java.util.Map<BlockPos, Block> padMaterials = new HashMap<>();
   final List<BlockPos> climbPads = new ArrayList<>();
   private final Map<BlockPos, java.util.UUID> padSites = new HashMap<>();

   void savePads(net.minecraft.nbt.CompoundTag parent) {
      var list = new net.minecraft.nbt.ListTag();
      for (BlockPos p : this.climbPads) {
         Block material = this.padMaterials.get(p);
         if (material == null || !this.padSites.containsKey(p) || list.size() >= 16) continue;
         var row = new net.minecraft.nbt.CompoundTag();
         row.putLong("Pos", p.asLong());
         row.putUUID("Site", this.padSites.get(p));
         row.putString("Block", BuiltInRegistries.BLOCK.getKey(material).toString());
         list.add(row);
      }
      parent.put("CivitasPads", list);
   }

   void loadPads(net.minecraft.nbt.CompoundTag parent) {
      this.climbPads.clear();
      this.padMaterials.clear();
      this.padSites.clear();
      var rows = parent.getList("CivitasPads", net.minecraft.nbt.Tag.TAG_COMPOUND);
      for (int i = 0; i < Math.min(rows.size(), 16); i++) {
         var row = rows.getCompound(i);
         String name = row.getString("Block");
         if (!CLIMB_PRIORITY.contains(name) || !row.hasUUID("Site")
               || !row.contains("Pos", net.minecraft.nbt.Tag.TAG_LONG)) continue;
         BlockPos p = BlockPos.of(row.getLong("Pos"));
         if (this.padMaterials.containsKey(p)) continue;
         this.climbPads.add(p);
         this.padSites.put(p, row.getUUID("Site"));
         this.padMaterials.put(p, BuiltInRegistries.BLOCK.get(ResourceLocation.parse(name)));
      }
      this.scaffoldCount = this.climbPads.size();
   }

   public void forgetPad(BlockPos p) {
      if (this.climbPads.remove(p)) {
         this.padMaterials.remove(p);
         this.padSites.remove(p);
         this.scaffoldCount = this.climbPads.size();
      }
   }
   private int scoutTries;
   private String scoutItem;
   private int searchRadius;
   private int searchCursor;
   private int approachFails;
   private int leafClears;
   private BlockPos keptGather;
   private final Map gatherBan;
   private final Map standBan;
   private BlockPos approachBlockPos;
   private int reachAttempts;
   /** Stump to replant after a log drop is picked up (sapling/propagule). */
   final ReplantQueue replants = new ReplantQueue();

   public CitizenGoal(CitizenEntity citizen) {
      this.state = CitizenGoal.State.IDLE;
      this.fetchPlanner = new FetchPlanner();
      this.debugLast = "-";
      this.progress = new TravelProgress();
      this.lastPosition = Vec3.ZERO;
      this.bestDistance = Double.MAX_VALUE;
      this.searchRadius = 12;
      this.gatherBan = new HashMap();
      this.standBan = new HashMap();
      this.citizen = citizen;
      this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
   }

   public boolean canUse() {
      return !this.citizen.level().isClientSide;
   }

   public boolean canContinueToUse() {
      return !this.citizen.level().isClientSide;
   }

   public boolean isInterruptable() {
      return false;
   }

   public void start() {
      this.state = CitizenGoal.State.IDLE;
      this.decisionCooldown = 20;
      this.workCooldown = 0;
      this.travelTicks = 0;
      this.progress.reset();
      this.lastPosition = this.citizen.position();
   }

   public void stop() {
      this.fetchSource = null;
      this.citizen.getNavigation().stop();
   }

   private int previousAge = -1;
   private boolean shortPulse;
   private boolean secondPulse;
   private boolean needsPulse;

   // GoalSelector may tick on either parity. Test crossed boundaries, not equality.
   static boolean crossed(int previous, int current, int period) {
      return previous >= 0 && current > previous && current / period > previous / period;
   }

   public void tick() {
      int age = this.citizen.tickCount;
      this.shortPulse = crossed(this.previousAge, age, 10);
      this.secondPulse = crossed(this.previousAge, age, 20);
      this.needsPulse = crossed(this.previousAge, age, 200);
      this.previousAge = age;
      Level var2 = this.citizen.level();
      if (var2 instanceof ServerLevel level) {
         Town town = this.citizen.town();
         if (town == null) {
            this.citizen.getNavigation().stop();
         } else {
            this.citizen.setNoActionTime(0);
            this.openBlockingDoors(level);
            this.closeDistantDoors(level);
            this.maintainNeeds();
            if (this.state == CitizenGoal.State.SLEEPING) {
               this.sleeping(level, town);
            } else if (this.state == CitizenGoal.State.EATING) {
               if ((this.actionTicks = burn(this.actionTicks)) <= 0) {
                  this.state = CitizenGoal.State.IDLE;
                  this.decisionCooldown = 30;
               }

            } else if (this.state == CitizenGoal.State.STUCK) {
               if ((this.actionTicks = burn(this.actionTicks)) <= 0) {
                  this.state = CitizenGoal.State.IDLE;
                  this.decisionCooldown = 20;
                  this.citizen.setActivity("重新尝试");
               }

            } else if (this.state == CitizenGoal.State.WANDERING) {
               if ((this.actionTicks = burn(this.actionTicks)) <= 0) {
                  this.state = CitizenGoal.State.IDLE;
                  this.decisionCooldown = 40;
               }

            } else if (this.state == CitizenGoal.State.GATHERING) {
               this.tickBreak(level, town);
            } else if (this.state == CitizenGoal.State.WORKING) {
               this.work(level, town);
            } else if (this.state != CitizenGoal.State.MOVING_SCOUT || !this.shortPulse || !this.scanOutward(level, town)) {
               if (this.isMoving()) {
                  this.tickTravel(level, town);
               } else if ((this.decisionCooldown = burn(this.decisionCooldown)) <= 0) {
                  this.chooseNext(level, town);
               }
            }
         }
      }
   }

   private void maintainNeeds() {
      if (this.needsPulse) {
         this.citizen.setHunger(this.citizen.hunger() - 1);
         if (!this.isNight(this.citizen.level().getDayTime())) {
            this.citizen.setEnergy(this.citizen.energy() - 1);
         }
      }

   }

   private boolean isMoving() {
      boolean var10000;
      switch (this.state.ordinal()) {
         case 1:
         case 3:
         case 5:
         case 7:
         case 8:
         case 9:
         case 12:
         case 13:
         case 14:
         case 15:
         case 16:
         case 17:
         case 18:
         case 19:
         case 20:
         case 21:
         case 22:
         case 23:
         case 24:
         case 25:
            var10000 = true;
            break;
         case 2:
         case 4:
         case 6:
         case 10:
         case 11:
         default:
            var10000 = false;
      }

      return var10000;
   }

   private boolean isNight(long dayTime) {
      long t = dayTime % 24000L;
      return t >= 13000L && t <= 23000L;
   }

   private void chooseNext(ServerLevel level, Town town) {
      if (!this.climbPads.isEmpty() && this.cleanupClimbPads(level)) {
         return;
      }
      if (this.tryPendingReplant(level, town)) {
         return;
      }
      if (!this.seekDrop(level)) {
         if (!this.escapeHole(level)) {
            if (this.citizen.hunger() >= 45 || !this.tryEat(level, town)) {
               if (this.citizen.hunger() >= 70 || this.random.nextInt(4) != 0 || !this.shopFoodAtMarket(level, town)) {
                  if (level.isRainingAt(this.citizen.blockPosition()) && this.citizen.energy() < 70) {
                     BuildingInstance cover = this.citizen.homeId() == null ? null : town.findBuilding(this.citizen.homeId());
                     if (cover == null || cover.status != BuildingStatus.COMPLETE) {
                        cover = town.townHall();
                     }

                     if (cover != null) {
                        if (this.citizen.blockPosition().closerThan(cover.corePos(), (double)5.0F)) {
                           this.citizen.getNavigation().stop();
                           this.state = CitizenGoal.State.IDLE;
                           this.decisionCooldown = 100;
                           this.citizen.setActivity("在屋内躲雨");
                           return;
                        }

                        if (this.startTravel(level, cover.corePos(), CitizenGoal.State.MOVING_WANDER)) {
                           this.citizen.setActivity("进屋躲雨");
                           return;
                        }
                     }
                  }

                  if (!this.isNight(level.getDayTime()) && this.citizen.energy() >= 18) {
                     if (!this.bootstrapSite(level, town)) {
                        JobType job = CivitasData.jobOrNull(this.citizen.jobId());
                        if (job != null) {
                           switch (job.action()) {
                              case FARM:
                                 if (!this.ensureTool(level, town, CitizenTools.Kind.HOE)) {
                                    return;
                                 }

                                 BuildingInstance farm = this.pickWorkBuilding(town, this.citizen.jobId());
                                 if (farm != null && this.startTravel(level, farm.corePos(), CitizenGoal.State.MOVING_WORK)) {
                                    this.targetBuilding = farm;
                                    this.citizen.setActivity("前往农田");
                                    return;
                                 }
                                 break;
                              case BUILD:
                                 if (this.chooseBuildStep(level, town)) {
                                    return;
                                 }
                                 break;
                              case HAUL:
                                 if (this.chooseHaul(level, town)) {
                                    return;
                                 }
                                 break;
                              case MINE:
                                 if (!this.ensureTool(level, town, CitizenTools.Kind.PICKAXE)) {
                                    return;
                                 }

                                 if (this.chooseMining(level, town)) {
                                    return;
                                 }
                                 break;
                              case LUMBER:
                                 if (!this.ensureTool(level, town, CitizenTools.Kind.AXE)) {
                                    return;
                                 }

                                 if (this.chooseLumber(level, town)) {
                                    return;
                                 }
                                 break;
                              case MERCHANT:
                                 if (this.chooseMerchant(level, town)) {
                                    return;
                                 }
                                 break;
                              case SMELT:
                                 if (this.chooseSmelt(level, town)) {
                                    return;
                                 }
                           }
                        }

                        if (!this.assignSiteWork(level, town)) {
                           this.releaseClaims(town);
                           if (!this.startWander(level, town)) {
                              this.citizen.setActivity("在城镇内闲逛");
                              this.decisionCooldown = 60;
                           }
                        }
                     }
                  } else {
                     BuildingInstance home = this.citizen.homeId() == null ? null : town.findBuilding(this.citizen.homeId());
                     if (home == null || home.status != BuildingStatus.COMPLETE) {
                        home = town.townHall();
                     }

                     this.sleepBed = home == null ? null : TownStructures.findFreeBed(level, home, this::avoidedStation);
                     BlockPos sleepTarget = this.sleepBed != null ? this.sleepBed : (home == null ? null : home.corePos());
                     if (this.avoidedStation(sleepTarget)) {
                        sleepTarget = null;
                     }
                     if (sleepTarget != null && this.startTravel(level, sleepTarget, CitizenGoal.State.MOVING_SLEEP)) {
                        this.citizen.setActivity(this.sleepBed != null ? "回家上床睡觉" : "回家休息");
                     } else {
                        this.sleepBed = null;
                        this.releaseClaims(town);
                        this.state = CitizenGoal.State.SLEEPING;
                        this.actionTicks = 100;
                        this.citizen.setActivity("无床可睡，就地休息");
                     }
                  }
               }
            }
         }
      }
   }

   private boolean shopFoodAtMarket(ServerLevel level, Town town) {
      BuildingInstance market = town.market();
      if (market != null && market.status == BuildingStatus.COMPLETE) {
         String food = this.findAffordableMarketFood(level, town);
         if (food == null) {
            return false;
         } else if (this.citizen.countItem(food) >= 3) {
            return false;
         } else if (this.startTravel(level, market.corePos(), CitizenGoal.State.MOVING_EAT)) {
            this.eatFromMarket = true;
            this.eatItem = food;
            this.citizen.setActivity("去市场采购食材");
            return true;
         } else {
            return false;
         }
      } else {
         return false;
      }
   }

   private boolean tryEat(ServerLevel level, Town town) {
      String carried = this.findFoodInInventory();
      if (carried != null) {
         this.eatFromInventory(carried);
         return true;
      } else {
         BuildingInstance market = town.market();
         if (market != null && market.status == BuildingStatus.COMPLETE) {
            String marketFood = this.findAffordableMarketFood(level, town);
            if (marketFood != null && this.startTravel(level, market.corePos(), CitizenGoal.State.MOVING_EAT)) {
               this.eatFromMarket = true;
               this.eatItem = marketFood;
               this.citizen.setActivity("去市场买食物");
               return true;
            }
         }

         if (MarketManager.funds(this.citizen) < 4) {
            String warehouseFood = this.findWarehouseFood(level, town);
            BuildingInstance warehouse = town.warehouse();
            if (warehouseFood != null && warehouse != null && this.startTravel(level, warehouse.corePos(), CitizenGoal.State.MOVING_EAT)) {
               this.eatFromMarket = false;
               this.eatItem = warehouseFood;
               this.citizen.setActivity("存款不足，去仓库领取救济口粮");
               return true;
            }
         }

         for(BuildingInstance site : town.buildingList()) {
            if (site.hasSiteChest && site.placedSteps < site.totalSteps) {
               Container chest = TownStorage.siteContainer(level, site);
               if (chest != null) {
                  for(String food : CivitasData.rules().foods()) {
                     if (TownStorage.count(List.of(chest), food) > 0 && this.startTravel(level, new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ), CitizenGoal.State.MOVING_EAT)) {
                        this.eatFromMarket = false;
                        this.eatFromSite = true;
                        this.eatSite = site;
                        this.eatItem = food;
                        this.citizen.setActivity("去工地箱拿口粮");
                        return true;
                     }
                  }
               }
            }
         }

         this.citizen.setActivity("饥饿：市场买不起或没货");
         this.citizen.adjustSatisfaction(-1);
         this.decisionCooldown = 300;
         return false;
      }
   }

   private String findFoodInInventory() {
      for(String food : CivitasData.rules().foods()) {
         if (this.citizen.countItem(food) > 0) {
            return food;
         }
      }

      return null;
   }

   private String findAffordableMarketFood(ServerLevel level, Town town) {
      int money = MarketManager.funds(this.citizen);

      for(String food : CivitasData.rules().foods()) {
         if (MarketManager.stock(level, town, food) > 0 && MarketManager.price(level, town, food) <= money) {
            return food;
         }
      }

      return null;
   }

   private String findWarehouseFood(ServerLevel level, Town town) {
      List<Container> containers = TownStorage.warehouseContainers(level, town);

      for(String food : CivitasData.rules().foods()) {
         if (TownStorage.count(containers, food) > 0) {
            return food;
         }
      }

      return null;
   }

   private void eatFromInventory(String food) {
      ItemStack removed = this.citizen.removeItem(food, 1);
      if (!removed.isEmpty()) {
         this.citizen.setHunger(this.citizen.hunger() + 45);
         this.citizen.adjustSatisfaction(3);
         this.citizen.setActivity("正在用餐：" + removed.getHoverName().getString());
         this.state = CitizenGoal.State.EATING;
         this.actionTicks = 40;
      }
   }

   private void eatAtDestination(ServerLevel level, Town town) {
      if (this.eatFromSite) {
         BuildingInstance site = this.eatSite;
         this.eatFromSite = false;
         this.eatSite = null;
         Container chest = site == null ? null : TownStorage.siteContainer(level, site);
         if (chest != null) {
            for(String candidate : CivitasData.rules().foods()) {
               ItemStack food = TownStorage.extract(List.of(chest), candidate, 1);
               if (!food.isEmpty()) {
                  ItemStack leftover = this.citizen.addItem(food);
                  if (!leftover.isEmpty()) {
                     Block.popResource(level, this.citizen.blockPosition(), leftover);
                  }

                  this.eatFromInventory(BuiltInRegistries.ITEM.getKey(food.getItem()).toString());
                  return;
               }
            }
         }

         this.citizen.setActivity("工地箱里没有口粮");
         this.state = CitizenGoal.State.IDLE;
         this.decisionCooldown = 80;
      } else {
         if (this.eatFromMarket) {
            String food = this.eatItem;
            if (food == null || !MarketManager.citizenBuy(this.citizen, level, town, food, 1)) {
               this.eatFromMarket = false;
               food = this.findWarehouseFood(level, town);
            }

            if (food != null && this.citizen.countItem(food) > 0) {
               this.eatFromInventory(food);
               return;
            }
         } else {
            ItemStack food = ItemStack.EMPTY;

            for(String candidate : CivitasData.rules().foods()) {
               food = TownStorage.extract(TownStorage.warehouseContainers(level, town), candidate, 1);
               if (!food.isEmpty()) {
                  break;
               }
            }

            if (!food.isEmpty()) {
               ItemStack leftover = this.citizen.addItem(food);
               if (!leftover.isEmpty()) {
                  Block.popResource(level, this.citizen.blockPosition(), leftover);
               }

               this.eatFromInventory(BuiltInRegistries.ITEM.getKey(food.getItem()).toString());
               return;
            }
         }

         this.citizen.setActivity("饥饿：没有领到食物");
         this.state = CitizenGoal.State.IDLE;
         this.decisionCooldown = 80;
      }
   }

   private boolean ensureTool(ServerLevel level, Town town, CitizenTools.Kind kind) {
      if (CitizenTools.holdingTool(this.citizen, kind)) {
         return true;
      } else if (CitizenTools.equipFromInventory(this.citizen, kind)) {
         return true;
      } else if (this.takeSiteTool(level, town, kind)) {
         return true;
      } else {
         MaterialGatherer.advanceInventory(this.citizen, "minecraft:stick");
         MaterialGatherer.advanceInventory(this.citizen, "minecraft:oak_planks");
         if (this.citizen.countItem("minecraft:oak_planks") < 3 || this.citizen.countItem("minecraft:stick") < 1) {
            BuildingInstance stash = this.targetBuilding != null && this.targetBuilding.hasSiteChest ? this.targetBuilding : this.findSiteWithItem(level, town, "minecraft:oak_planks");
            if (stash != null && this.citizen.countItem("minecraft:oak_planks") < 3 && this.pullFromSiteChest(level, town, stash, "minecraft:oak_planks", 8)) {
               this.citizen.setActivity("去工地箱取木板");
               return false;
            }
         }

         CitizenTools.Recipe recipe = CitizenTools.chooseRecipe(this.citizen, level, town, kind);
         if (recipe == null) {
            if (!this.startSupply(level, town, "minecraft:oak_log", (BuildingInstance)null) && !this.startSupply(level, town, "minecraft:cobblestone", (BuildingInstance)null) && !this.startSupply(level, town, "minecraft:raw_iron", (BuildingInstance)null)) {
               this.citizen.setActivity("缺少工具材料，暂时无法工作");
               this.decisionCooldown = 100;
               return false;
            } else {
               this.citizen.setActivity("野外寻找工具材料");
               return false;
            }
         } else {
            BlockPos table = CitizenTools.findCraftingTable(level, town, this.citizen, this::avoidedStation);
            if (table == null) {
               BuildingInstance stationSite = this.targetBuilding != null && this.targetBuilding.hasSiteChest ? this.targetBuilding : this.findSiteWithItem(level, town, "minecraft:crafting_table");
               if (stationSite != null && this.ensureStation(level, town, stationSite, "minecraft:crafting_table", null)) {
                  this.citizen.setActivity("先去放一张合成台");
                  return false;
               } else {
                  this.citizen.setActivity("城镇没有可用的工作台");
                  this.decisionCooldown = 100;
                  return false;
               }
            } else {
               this.craftingTable = table;
               this.craftRecipe = recipe;
               boolean hasIngredients = this.citizen.countItem(recipe.material()) >= recipe.materialCount() && this.citizen.countItem("minecraft:stick") >= 2;
               if (hasIngredients) {
                  if (this.startTravel(level, table, CitizenGoal.State.MOVING_CRAFT)) {
                     CitizenEntity var13 = this.citizen;
                     String var14 = this.toolLabel(kind);
                     var13.setActivity("前往工作台合成" + var14);
                     return false;
                  } else {
                     return false;
                  }
               } else {
                  int availableMaterial = CitizenTools.countItems(this.citizen, town, level, recipe.material());
                  int availableSticks = CitizenTools.countItems(this.citizen, town, level, "minecraft:stick");
                  int availablePlanks = CitizenTools.countItems(this.citizen, town, level, "minecraft:oak_planks");
                  if (availableMaterial < recipe.materialCount() && this.startSupply(level, town, recipe.material(), (BuildingInstance)null)) {
                     CitizenEntity var10000 = this.citizen;
                     String var10001 = this.shortName(recipe.material());
                     var10000.setActivity("补给工具材料：" + var10001);
                     return false;
                  } else if (availableSticks < 2 && availablePlanks < 2 && this.startSupply(level, town, "minecraft:stick", (BuildingInstance)null)) {
                     this.citizen.setActivity("补给木棍以合成工具");
                     return false;
                  } else {
                     BuildingInstance warehouse = town.warehouse();
                     if (warehouse != null && this.startTravel(level, warehouse.corePos(), CitizenGoal.State.MOVING_MATERIALS)) {
                        this.citizen.setActivity("去仓库领取工具材料");
                        return false;
                     } else if (!this.startSupply(level, town, recipe.material(), (BuildingInstance)null) && !this.startSupply(level, town, "minecraft:oak_log", (BuildingInstance)null)) {
                        this.citizen.setActivity("没有仓库可领取工具材料");
                        this.decisionCooldown = 100;
                        return false;
                     } else {
                        return false;
                     }
                  }
               }
            }
         }
      }
   }

   private String toolLabel(CitizenTools.Kind kind) {
      String var10000;
      switch (kind) {
         case HOE -> var10000 = "锄头";
         case PICKAXE -> var10000 = "镐子";
         case AXE -> var10000 = "斧头";
         default -> throw new MatchException((String)null, (Throwable)null);
      }

      return var10000;
   }

   private BuildingInstance pickWorkBuilding(Town town, String jobId) {
      List<BuildingInstance> buildings = town.completedWithJob(jobId);
      return buildings.isEmpty() ? null : (BuildingInstance)buildings.get(this.random.nextInt(buildings.size()));
   }

   private boolean startRamp(ServerLevel level, Town town, BuildingInstance site, BlockPos goal) {
      if (site.status != BuildingStatus.CONSTRUCTION || goal.getY() < site.originY + 5
            || (site.ramp.active() ? !site.ramp.extend(level, site, goal)
               : !site.ramp.plan(level, town, site, goal, this.citizen.blockPosition()))) return false;
      this.stashHand();
      this.buildTarget = null;
      this.plannedPad = null;
      this.citizen.getNavigation().stop();
      this.state = State.IDLE;
      this.decisionCooldown = 1;
      this.debugLast = "ramp-plan:" + site.ramp.size();
      this.citizen.setActivity("规划外侧施工楼梯");
      TownManager.markDirty(level);
      return true;
   }

   private boolean walkRamp(ServerLevel level, BlockPos stand, String message) {
      long now = level.getGameTime();
      if (!stand.equals(this.lastRampStand)) {
         this.rampWalkSince = now;
         this.lastRampStand = stand;
      } else if (now - this.rampWalkSince > 240) {
         this.lastRampStand = null;
         this.targetBuilding.ramp.pause(now, WorkRamp.Issue.ACCESS);
         return false;
      }
      if (stand.equals(this.citizen.blockPosition())) {
         this.citizen.getNavigation().stop();
         this.citizen.getMoveControl().setWantedPosition(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5, 0.55);
         this.decisionCooldown = 4;
         this.citizen.setActivity("调整施工站位");
         this.state = State.IDLE;
         return true;
      }
      this.blockAction = null;
      this.targetBlock = null;
      this.citizen.setActivity(message);
      this.debugLast = "ramp-walk:" + stand.toShortString();
      return this.beginMove(level, stand, State.MOVING_BLOCK);
   }

   boolean workRamp(ServerLevel level, Town town, BuildingInstance site) {
      WorkRamp ramp = site.ramp;
      if (!ramp.active()) return false;
      if (ramp.inspect(level)) TownManager.markDirty(level);
      if (!ramp.retiring() && site.status != BuildingStatus.CONSTRUCTION) {
         ramp.retire();
         TownManager.markDirty(level);
      }
      long now = level.getGameTime();
      if (ramp.next() == null || this.citizen.blockPosition().distSqr(ramp.next()) > 48 * 48 || !ramp.acquire(this.citizen.getUUID(), now)) return false;
      BlockPos pos = ramp.next();
      if (!level.hasChunkAt(pos)) {
         ramp.pause(now, WorkRamp.Issue.UNLOADED);
         return false;
      }
      this.targetBuilding = site;
      if (ramp.retiring()) {
         if (!ramp.owns(pos) || !level.getBlockState(pos).is(Blocks.OAK_PLANKS)) {
            ramp.removed();
            TownManager.markDirty(level);
            return true;
         }
         if (this.citizen.getBoundingBox().intersects(new AABB(pos.above())))
            return this.walkRamp(level, ramp.workStand(), "走下施工楼梯");
         if (WorkRamp.occupied(level, pos.above())) {
            ramp.pause(now, WorkRamp.Issue.OCCUPIED);
            return false;
         }
         if (!CitizenBlocks.inReach(this.citizen, pos)) {
            BlockPos approach = this.findReachStand(level, pos, true);
            if (approach == null || approach.below().equals(pos)) approach = ramp.entry();
            return this.walkRamp(level, approach, "回收施工楼梯");
         }
         if (!level.destroyBlock(pos, false, this.citizen)) {
            ramp.postpone(now);
            return false;
         }
         ramp.removed();
         this.storeOrDrop(level, new ItemStack(Blocks.OAK_PLANKS));
         this.citizen.setActivity("回收施工楼梯木板");
      } else {
         if (!WorkRamp.open(level, pos)) {
            ramp.retire();
            TownManager.markDirty(level);
            return false;
         }
         if (this.citizen.countItem(WorkRamp.MATERIAL) == 0) {
            this.stashHand();
            if (this.citizen.countItem(WorkRamp.MATERIAL) == 0) {
               var supply = this.rampSupply.supply(level, town, site, this.citizen, p -> this.findFetchStand(level, p));
               if (supply.walk() != null) return this.walkRamp(level, supply.walk(), "为施工楼梯取木板");
               if (supply.collected() > 0) {
                  TownManager.markDirty(level);
                  this.citizen.setActivity("领到施工楼梯木板 ×" + supply.collected());
                  this.decisionCooldown = 2;
                  return true;
               }
               ramp.pause(now, supply.issue());
               if (supply.issue() == WorkRamp.Issue.FULL)
                  return this.makeInventoryRoom(level, site, WorkRamp.MATERIAL);
               return false;
            }
         }
         if (!CitizenBlocks.inReach(this.citizen, pos) || this.citizen.getBoundingBox().intersects(new AABB(pos))) {
            BlockPos stand = ramp.workStand();
            if (!stand.equals(this.citizen.blockPosition()) && this.citizen.blockPosition().distSqr(stand) < 24 * 24) {
               BlockPos nearer = this.findReachStand(level, pos, true);
               if (nearer != null && !nearer.above().equals(pos)) stand = nearer;
            }
            return this.walkRamp(level, stand, "前往施工楼梯");
         }
         if (!ramp.supported(level)) {
            ramp.pause(now, WorkRamp.occupied(level, pos) ? WorkRamp.Issue.OCCUPIED : WorkRamp.Issue.ACCESS);
            return false;
         }
         ItemStack paid = this.citizen.removeItem(WorkRamp.MATERIAL, 1);
         if (paid.isEmpty()) return false;
         if (!CitizenBlocks.place(level, this.citizen, pos, Blocks.OAK_PLANKS.defaultBlockState())) {
            this.storeOrDrop(level, paid);
            ramp.postpone(now);
            return false;
         }
         ramp.placed();
         this.citizen.setActivity("搭设施工楼梯 " + ramp.built() + "/" + ramp.size());
      }
      this.lastRampStand = null;
      this.debugLast = "ramp:" + ramp.built() + "/" + ramp.size();
      this.state = State.IDLE;
      this.decisionCooldown = 4;
      TownManager.markDirty(level);
      return true;
   }

   private boolean chooseBuildStep(ServerLevel level, Town town) {
      for (BuildingInstance candidate : town.buildings.values()) {
         if (candidate.ramp.active() && this.workRamp(level, town, candidate)) return true;
      }
      BuildingInstance site = this.pickConstruction(town);
      if (site == null) {
         this.citizen.setActivity("暂无建造任务");
         this.decisionCooldown = 80;
         return false;
      } else {
         if (site.status == BuildingStatus.AWAITING_MATERIALS || site.status == BuildingStatus.PLANNED) {
            Map<String, Integer> missing = TownManager.missingMaterials(level, town, site, site.type() == null ? Map.of() : site.type().buildMaterials());
            if (!missing.isEmpty()) {
               String need = (String)missing.keySet().iterator().next();
               this.debugLast = "waitMat:" + need;
               if (this.requestOrSupply(level, town, need, site)) {
                  return true;
               }

               CitizenEntity var22 = this.citizen;
               String var30 = site.typeName();
               var22.setActivity("等待材料：" + var30 + "（缺 " + this.shortName(need) + "）");
               this.decisionCooldown = 80;
               return false;
            }
         }

         ConstructionManager.ensureTasks(site);
         ConstructionManager.excavateAirCells(level, site);
         BuildTask claimed = ConstructionManager.claim(site, this.citizen.getUUID(), level.getGameTime());
         TownStructures.BuildTarget var10000;
         if (claimed == null) {
            var10000 = site.buildTasks.isEmpty() ? TownStructures.currentBuildTarget(site) : null;
         } else {
            Objects.requireNonNull(level);
            var10000 = ConstructionManager.nextOpen(site, claimed, level::getBlockState);
         }

         TownStructures.BuildTarget next = var10000;
         if (next == null) {
            String var29 = BuildingType.kindOf(site.typeId);
            this.debugLast = "noClaim:" + var29 + (claimed == null ? ":c0" : ":c1") + ":" + ConstructionManager.debugClaimInfo(site, this.citizen.getUUID(), level.getGameTime());
            if (ConstructionManager.exhausted(site)) {
               TownStructures.finish(level, site);
               TownManager.onBuildingCompleted(level, town, site, this.citizen);
               return true;
            } else if (this.openPathToSite(level, site)) {
               this.citizen.setActivity("工地被堵，先挖开一条通路");
               return true;
            } else {
               this.citizen.setActivity("工地暂时没有可认领的任务");
               this.decisionCooldown = 40;
               return false;
            }
         } else {
            ItemStack held = this.citizen.getMainHandItem();
            next = next.forExisting(level.getBlockState(next.pos()));
            String itemId = next.itemId();
            ResourceLocation needed = itemId == null || itemId.isBlank() ? null : ResourceLocation.tryParse(itemId);
            if (needed == null) {
               // Some blocks (e.g. potted flowers) have no single item form.
               // Leave the cell pending and let other workers take the next task.
               ConstructionManager.noteUnreachable(site, next.pos(), this.citizen.getUUID(), level.getGameTime());
               this.debugLast = "unmapped:" + BuiltInRegistries.BLOCK.getKey(next.state().getBlock());
               this.citizen.setActivity("蓝图方块缺少物品映射，先做其他工序");
               this.decisionCooldown = 20;
               return false;
            }
            if (held.isEmpty() || !BuiltInRegistries.ITEM.getKey(held.getItem()).equals(needed)) {
               if (!held.isEmpty()) {
                  this.releaseHeld(level, town);
                  if (!this.citizen.getMainHandItem().isEmpty()) {
                     if (this.makeInventoryRoom(level, site, itemId)) return true;
                     // A full bag and chest need not block another cell that uses
                     // what the worker already carries.
                     ConstructionManager.noteUnreachable(site, next.pos(), this.citizen.getUUID(), level.getGameTime());
                     this.citizen.setActivity("背包已满，先找能用上手中材料的工序");
                     this.decisionCooldown = 20;
                     return true;
                  }
               }

               int crafted = MaterialGatherer.advanceInventorySteps(this.citizen, itemId);
               if (crafted == 2) {
                  CitizenEntity var21 = this.citizen;
                  String var28 = this.shortName(itemId);
                  var21.setActivity("熔炼 " + var28 + "（消耗一份燃料）");
                  this.decisionCooldown = 70;
                  return true;
               }

               ItemStack fromBackpack = this.citizen.removeItem(itemId, 1);
               if (fromBackpack.isEmpty()) {
                  if (this.startClearFallback(level, site, next)) {
                     return true;
                  }

                  FetchPlanner.Pickup pickup = this.fetchPlanner.choose(level, town, site, itemId, this.citizen.blockPosition(), (pos) -> CitizenBlocks.inReach(this.citizen, pos) ? this.citizen.blockPosition() : this.findFetchStand(level, pos));
                  if (pickup.source() != null) {
                     this.pendingBuildItem = itemId;
                     this.targetBuilding = site;
                     this.fetchSource = pickup.source();
                     this.beginMove(level, pickup.stand(), CitizenGoal.State.MOVING_BUILD_FETCH);
                     CitizenEntity var20 = this.citizen;
                     String var27 = this.fetchSource.siteChest() ? "去工地箱取 " : "去仓库箱取 ";
                     var20.setActivity(var27 + this.shortName(itemId));
                     return true;
                  }

                  if (pickup.stocked()) {
                     BlockPos chestPos = new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
                     BlockPos chestStand = this.findReachStand(level, chestPos);
                     this.debugLast = "stocked:" + itemId + " cs=" + TownStorage.countSite(level, site, itemId) + " cw=" + TownStorage.countWarehouse(level, town, itemId) + " ch=" + String.valueOf(TownStorage.siteContainer(level, site) == null ? "-" : TownStorage.siteContainer(level, site).getContainerSize()) + " fs=" + (chestStand == null ? "0" : chestStand.toShortString()) + " inr=" + (CitizenBlocks.inReach(this.citizen, chestPos) ? "1" : "0");
                     if (this.openPathToSite(level, site)) {
                        this.citizen.setActivity("通道被堵，先挖开挡路的方块");
                        return true;
                     }

                     this.citizen.setActivity("有建材但暂时走不到，稍后重试");
                     this.decisionCooldown = 40;
                     return this.startClearFallback(level, site, next);
                  }

                  if (this.requestOrSupply(level, town, itemId, site)) {
                     this.debugLast = "request:" + itemId;
                     return true;
                  }

                  this.debugLast = "noMat:" + itemId;
                  CitizenEntity var19 = this.citizen;
                  String var26 = this.shortName(itemId);
                  var19.setActivity("去备 " + var26);
                  this.decisionCooldown = 20;
                  return false;
               }

               this.citizen.setMainHandItem(fromBackpack);
            }

            this.plannedPad = null;
            this.buildTarget = next;
            this.targetBuilding = site;
            String var10001 = next.itemId();
            this.debugLast = "go:" + var10001 + "@" + next.pos().toShortString();
            BlockPos stand = this.findReachStand(level, next.pos(), true);
            if (stand == null) {
               if (this.startRamp(level, town, site, next.pos())) return true;
               if (this.planWorkStep(level, next.pos())) return true;
               boolean climbing = this.prepareHighAccess(level, site, next.pos());
               stand = this.findReachStand(level, next.pos(), true);
               if (stand == null && climbing) {
                  // Crafting/fetching ladders or still stacking climb aids.
                  return true;
               }
            }
            if (stand == null) {
               var10001 = next.itemId();
               this.debugLast = "go:" + var10001 + "@" + next.pos().toShortString() + ":nostand";
               if (this.openPathToSite(level, site)) {
                  this.citizen.setActivity("被关在工地里，先挖开门洞");
                  return true;
               } else {
                  ConstructionManager.noteUnreachable(site, next.pos(), this.citizen.getUUID(), level.getGameTime());
                  this.buildTarget = null;
                  CitizenEntity var18 = this.citizen;
                  var10001 = this.shortName(next.itemId());
                  var18.setActivity("找不到放置位置：" + var10001);
                  this.decisionCooldown = 60;
                  this.releaseHeld(level, town);
                  return false;
               }
            } else {
               this.target = stand;
               this.state = CitizenGoal.State.MOVING_BUILD_STEP;
               this.travelTicks = 0;
               this.progress.reset();
               this.lastPosition = this.citizen.position();
               this.beginMove(level, stand, CitizenGoal.State.MOVING_BUILD_STEP);
               CitizenEntity var17 = this.citizen;
               var10001 = this.shortName(next.itemId());
               var17.setActivity("搬运 " + var10001 + " 前往 " + next.pos().toShortString());
               return true;
            }
         }
      }
   }

   private boolean openPathToSite(ServerLevel level, BuildingInstance site) {
      TownStructures.BuildTarget obstacle = ConstructionManager.pathObstacle(level, site, (pos) -> this.findReachStand(level, pos) != null);
      if (obstacle == null) {
         this.debugLast = this.debugLast + "|op:none";
         return false;
      } else {
         String var10001 = this.debugLast;
         this.debugLast = var10001 + "|op:" + obstacle.pos().toShortString();
         boolean cleared = this.startClearFallback(level, site, obstacle);
         this.openingPassage = cleared;
         if (!cleared) {
            this.debugLast = this.debugLast + ":bail";
         }

         return cleared;
      }
   }

   private void releaseClaims(Town town) {
      if (town != null) {
         for(BuildingInstance building : town.buildings.values()) {
            ConstructionManager.release(building, this.citizen.getUUID());
         }

      }
   }

   private boolean startClearFallback(ServerLevel level, BuildingInstance site, TownStructures.BuildTarget next) {
      BlockState there = level.getBlockState(next.pos());
      boolean lowerBlocked = next.obstructedBy(there);
      boolean upperBlocked = false;
      if (next.doorLower()) {
         BlockState upper = level.getBlockState(next.pos().above());
         upperBlocked = !upper.isAir() && !upper.canBeReplaced() && !(upper.getBlock() instanceof DoorBlock);
      }

      if (!lowerBlocked && !upperBlocked) {
         return false;
      } else {
         BlockPos stand = this.findReachStand(level, lowerBlocked ? next.pos() : next.pos().above());
         if (stand == null && upperBlocked) {
            stand = this.findReachStand(level, next.pos().above());
         }

         if (stand == null) {
            return false;
         } else {
            this.pendingBuildItem = null;
            this.plannedPad = null;
            this.buildTarget = next;
            this.targetBuilding = site;
            this.clearingBlock = true;
            this.openingPassage = false;
            String var10001 = next.itemId();
            this.debugLast = "clear:" + var10001 + "@" + next.pos().toShortString();
            this.target = stand;
            this.state = CitizenGoal.State.MOVING_BUILD_STEP;
            this.travelTicks = 0;
            this.progress.reset();
            this.lastPosition = this.citizen.position();
            this.beginMove(level, stand, CitizenGoal.State.MOVING_BUILD_STEP);
            this.citizen.setActivity("先挖开挡路的方块");
            return true;
         }
      }
   }

   private void skipFetchSource(ServerLevel level) {
      this.fetchPlanner.defer(this.fetchSource, level.getGameTime());
      this.abandonBuildFetch("取货路线受阻，先试其他箱子");
   }

   private void abandonBuildFetch(String why) {
      this.citizen.getNavigation().stop();
      this.pendingBuildItem = null;
      this.targetBuilding = null;
      this.buildTarget = null;
      this.fetchSource = null;
      this.state = CitizenGoal.State.IDLE;
      this.decisionCooldown = 20;
      this.citizen.setActivity(why);
   }

   private Container activeBuildFetchContainer(ServerLevel level, Town town) {
      Container current = TownStorage.containerAt(level, this.fetchSource.pos());
      if (this.fetchSource.matches(current) && town.buildings.get(this.targetBuilding.id) == this.targetBuilding) {
         if (this.fetchSource.siteChest()) {
            return TownStorage.currentSiteSlot(level, this.targetBuilding, this.fetchSource) ? current : null;
         } else {
            for(BuildingInstance warehouse : town.buildings.values()) {
               if (warehouse.isOperational() && warehouse.type() != null && warehouse.type().storage() && warehouse.contains(this.fetchSource.pos())) {
                  return current;
               }
            }

            return null;
         }
      } else {
         return null;
      }
   }

   private String shortName(String itemId) {
      ResourceLocation id = ResourceLocation.tryParse(itemId);
      if (id == null) {
         return itemId;
      } else {
         Item item = (Item)BuiltInRegistries.ITEM.get(id);
         return item == BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("minecraft", "air")) ? id.getPath() : (new ItemStack(item)).getHoverName().getString();
      }
   }

   private BuildingInstance pickConstruction(Town town) {
      BuildingInstance best = null;
      int bestScore = Integer.MIN_VALUE;
      UUID self = this.citizen.getUUID();

      for(BuildingInstance building : town.buildingList()) {
         if (building.status == BuildingStatus.CONSTRUCTION || building.status == BuildingStatus.UNDER_CONSTRUCTION || building.status == BuildingStatus.UPGRADING || building.status == BuildingStatus.UNDER_RENOVATION || building.status == BuildingStatus.AWAITING_MATERIALS || building.status == BuildingStatus.PLANNED) {
            int score = constructionPriority(building, self);
            if (best == null || score > bestScore || score == bestScore && building.createdTick < best.createdTick) {
               best = building;
               bestScore = score;
            }
         }
      }

      return best;
   }

   private static boolean claimHolderAlive(Town town, UUID claimId) {
      if (claimId != null && town != null) {
         for(CitizenRecord record : town.citizens.values()) {
            if (claimId.equals(record.entityId) && record.alive) {
               return true;
            }
         }

         return false;
      } else {
         return false;
      }
   }

   private int backpackRoomFor(String itemId) {
      ResourceLocation id = ResourceLocation.tryParse(itemId);
      Item item = id == null ? null : (Item)BuiltInRegistries.ITEM.get(id);
      if (item == null) {
         return 1;
      } else {
         int maxStack = Math.min(64, (new ItemStack(item)).getMaxStackSize());
         int room = 0;

         for(int i = 0; i < this.citizen.inventory().getContainerSize(); ++i) {
            ItemStack stack = this.citizen.inventory().getItem(i);
            if (stack.isEmpty()) {
               room += maxStack;
            } else if (stack.is(item) && !CitizenEntity.isReserved(stack)) {
               room += Math.max(0, maxStack - stack.getCount());
            }
         }

         ItemStack hand = this.citizen.getMainHandItem();
         return Math.min(maxStack, room + (hand.isEmpty() ? 1 : 0));
      }
   }

   private static int constructionPriority(BuildingInstance building, UUID self) {
      String kind = BuildingType.kindOf(building.typeId);
      int score = 0;
      if ("builder_hut".equals(kind)) {
         score += 1000;
      } else if ("warehouse".equals(kind)) {
         // Prefer finishing storage before the builder hut so material overflow has a home.
         score += 1100;
      } else if ("town_hall".equals(kind)) {
         score += 600;
         if (building.status != BuildingStatus.COMPLETE && building.status != BuildingStatus.ACTIVE) {
            score += 5000;
         }
      }

      if (building.status != BuildingStatus.CONSTRUCTION && building.status != BuildingStatus.UNDER_CONSTRUCTION) {
         if (building.status != BuildingStatus.UPGRADING && building.status != BuildingStatus.UNDER_RENOVATION) {
            if (building.status == BuildingStatus.AWAITING_MATERIALS || building.status == BuildingStatus.PLANNED) {
               score += 20;
            }
         } else {
            score += 40;
         }
      } else {
         score += 50;
      }

      if (self != null && self.equals(building.workClaimCitizen)) {
         score += 200;
      }

      return score;
   }

   private boolean chooseHaul(ServerLevel level, Town town) {
      SupplyBoard.pruneDone(town);
      BuildingInstance warehouse = town.warehouse();
      SupplyRequest deliver = SupplyBoard.nextHaulDelivery(town, level);
      if (deliver != null && warehouse != null) {
         BuildingInstance workplace = deliver.workplaceId == null ? null : (BuildingInstance)town.buildings.get(deliver.workplaceId);
         if (workplace == null) {
            workplace = SupplyBoard.workplaceFor(town, deliver.kind);
         }

         if (workplace != null && !this.citizen.inventory().isEmpty() && this.supplyDeliverToWorkplace && deliver.id.equals(this.supplyRequestId) && this.startTravel(level, workplace.corePos(), CitizenGoal.State.MOVING_HAUL_DROP)) {
            this.targetBuilding = workplace;
            CitizenEntity var16 = this.citizen;
            String var20 = workplace.typeName();
            var16.setActivity("送料给" + var20 + "：" + this.shortName(deliver.inputItem));
            return true;
         }

         if (workplace != null && TownStorage.countWarehouse(level, town, deliver.inputItem) > 0) {
            ItemStack taken = TownStorage.extract(TownStorage.warehouseContainers(level, town), deliver.inputItem, Math.min(32, deliver.amount));
            if (!taken.isEmpty()) {
               this.storeOrDrop(level, taken);
               this.supplyRequestId = deliver.id;
               this.supplyDeliverToWorkplace = true;
               if (this.startTravel(level, workplace.corePos(), CitizenGoal.State.MOVING_HAUL_DROP)) {
                  this.targetBuilding = workplace;
                  CitizenEntity var15 = this.citizen;
                  String var19 = workplace.typeName();
                  var15.setActivity("送料给" + var19 + "：" + this.shortName(deliver.inputItem));
                  return true;
               }
            }
         }
      }

      SupplyRequest pickup = SupplyBoard.nextHaulPickup(town, level);
      if (pickup != null && warehouse != null) {
         BuildingInstance workplace = pickup.workplaceId == null ? null : (BuildingInstance)town.buildings.get(pickup.workplaceId);
         if (workplace == null) {
            workplace = SupplyBoard.workplaceFor(town, pickup.kind);
         }

         if (workplace != null && this.startTravel(level, workplace.corePos(), CitizenGoal.State.MOVING_HAUL_PICKUP)) {
            this.targetBuilding = workplace;
            this.supplyRequestId = pickup.id;
            this.supplyDeliverToWorkplace = false;
            CitizenEntity var14 = this.citizen;
            String var18 = this.shortName(pickup.outputItem);
            var14.setActivity("取成品入库：" + var18);
            return true;
         }
      }

      if (!this.citizen.inventory().isEmpty() && this.deliverCarried(level, town)) {
         return true;
      } else if (warehouse == null) {
         String shortage = this.firstConstructionShortage(level, town);
         BuildingInstance site = this.pickConstruction(town);
         if (shortage != null && this.requestOrSupply(level, town, shortage, site)) {
            return true;
         } else {
            this.citizen.setActivity("没有可用仓库");
            this.decisionCooldown = 80;
            return false;
         }
      } else {
         if (!this.citizen.inventory().isEmpty()) {
            this.supplyDeliverToWorkplace = false;
            if (this.deliverCarried(level, town)) {
               return true;
            }

            if (this.startTravel(level, warehouse.corePos(), CitizenGoal.State.MOVING_HAUL_DROP)) {
               this.citizen.setActivity("搬运入库：" + this.citizen.carriedSummary());
               return true;
            }
         }

         String shortage = this.firstConstructionShortage(level, town);
         if (shortage != null && TownStorage.countWarehouse(level, town, shortage) <= 0) {
            if (SupplyBoard.requestIfSpecialist(level, town, shortage, 16, this.pickConstruction(town))) {
               CitizenEntity var13 = this.citizen;
               String var17 = this.shortName(shortage);
               var13.setActivity("已向专岗派单：" + var17);
               this.decisionCooldown = 40;
               return true;
            }

            if (this.startSupply(level, town, shortage, warehouse)) {
               return true;
            }
         }

         BuildingInstance source = this.pickHaulSource(level, town);
         if (source == null) {
            if (shortage != null) {
               CitizenEntity var10000 = this.citizen;
               String var10001 = this.shortName(shortage);
               var10000.setActivity("补货请求：" + var10001 + "（野外暂无）");
            } else {
               this.citizen.setActivity("仓库暂无待运货物");
            }

            this.decisionCooldown = 80;
            return false;
         } else if (this.startTravel(level, source.corePos(), CitizenGoal.State.MOVING_HAUL_PICKUP)) {
            this.targetBuilding = source;
            this.supplyDeliverToWorkplace = false;
            this.citizen.setActivity("前往取货：" + source.typeName());
            return true;
         } else {
            return false;
         }
      }
   }

   private boolean requestOrSupply(ServerLevel level, Town town, String itemId, BuildingInstance site) {
      MaterialGatherer.advanceInventory(this.citizen, itemId);
      if (this.citizen.countItem(itemId) > 0) {
         return false;
      } else if (TownStorage.countWarehouse(level, town, itemId) <= 0 && (site == null || TownStorage.countSite(level, site, itemId) <= 0)) {
         SupplyRequest.Kind kind = SupplyRequest.kindForItem(itemId);
         if (SupplyBoard.hasSpecialist(town, kind) && SupplyBoard.requestIfSpecialist(level, town, itemId, 16, site)) {
            CitizenEntity var10000 = this.citizen;
            String var10001 = this.shortName(itemId);
            var10000.setActivity("已派单：" + var10001 + "（等专岗/快递）");
            this.decisionCooldown = 50;
            return true;
         } else {
            boolean started = this.startSupply(level, town, itemId, site);
            if (!started && !this.debugLast.startsWith("gather:")) {
               this.debugLast = "supplyFail:" + itemId;
            }

            return started;
         }
      } else {
         return false;
      }
   }

   private boolean chooseSmelt(ServerLevel level, Town town) {
      SupplyBoard.pruneDone(town);
      SupplyRequest req = SupplyBoard.findClaimed(town, this.citizen.getUUID());
      if (req == null || req.kind != SupplyRequest.Kind.SMELT) {
         req = SupplyBoard.claimNext(town, this.citizen.getUUID(), SupplyRequest.Kind.SMELT);
      }

      if (req == null) {
         this.citizen.setActivity("熔炼工：暂无烧制订单");
         this.decisionCooldown = 80;
         return false;
      } else {
         this.supplyRequestId = req.id;
         BuildingInstance workplace = req.workplaceId == null ? null : (BuildingInstance)town.buildings.get(req.workplaceId);
         if (workplace == null) {
            workplace = SupplyBoard.workplaceFor(town, SupplyRequest.Kind.SMELT);
            if (workplace != null) {
               req.workplaceId = workplace.id;
            }
         }

         String input = req.inputItem;
         String output = req.outputItem;
         if (input == null || input.isBlank()) {
            input = MaterialGatherer.smeltInputOf(output);
            req.inputItem = input;
         }

         if (this.citizen.countItem(input) <= 0 && workplace != null) {
            ItemStack pulled = TownStorage.extract(TownStorage.containersFor(level, workplace), input, 8);
            if (!pulled.isEmpty()) {
               this.storeOrDrop(level, pulled);
            }
         }

         if (this.citizen.countItem(input) <= 0 && TownStorage.countWarehouse(level, town, input) > 0) {
            ItemStack pulled = TownStorage.extract(TownStorage.warehouseContainers(level, town), input, 8);
            if (!pulled.isEmpty()) {
               this.storeOrDrop(level, pulled);
            }
         }

         if (this.citizen.countItem(input) > 0) {
            req.status = SupplyRequest.Status.PRODUCING;
            int before = this.citizen.countItem(output);
            MaterialGatherer.tryFieldSmelt(this.citizen, output);
            int produced = this.citizen.countItem(output) - before;
            if (produced > 0 && workplace != null) {
               for(int i = 0; i < this.citizen.inventory().getContainerSize(); ++i) {
                  ItemStack stack = this.citizen.inventory().getItem(i);
                  if (!stack.isEmpty()) {
                     ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                     if (id != null && output.equals(id.toString())) {
                        ItemStack take = this.citizen.inventory().removeItem(i, stack.getCount());
                        int left = TownStorage.insert(TownStorage.containersFor(level, workplace), take);
                        if (left > 0) {
                           this.storeOrDrop(level, take.copyWithCount(left));
                        }
                     }
                  }
               }

               req.status = SupplyRequest.Status.READY;
               TownManager.addContribution(town, this.citizen, produced);
               CitizenEntity var17 = this.citizen;
               String var19 = this.shortName(output);
               var17.setActivity("烧制完成：" + var19 + " ×" + produced + "（待快递）");
               TownManager.markDirty(level);
               this.decisionCooldown = 20;
               return true;
            }
         }

         req.status = SupplyRequest.Status.NEED_INPUT;
         if (this.startSupply(level, town, input, workplace)) {
            CitizenEntity var16 = this.citizen;
            String var18 = this.shortName(input);
            var16.setActivity("熔炼工自寻原料：" + var18);
            return true;
         } else {
            CitizenEntity var10000 = this.citizen;
            String var10001 = this.shortName(input);
            var10000.setActivity("等待快递送来 " + var10001);
            this.decisionCooldown = 60;
            return true;
         }
      }
   }

   private String firstConstructionShortage(ServerLevel level, Town town) {
      BuildingInstance site = this.pickConstruction(town);
      if (site != null && site.type() != null) {
         Map<String, Integer> missing = TownManager.missingMaterials(level, town, site, site.type().buildMaterials());
         if (missing.isEmpty()) {
            TownStructures.BuildTarget next = TownStructures.currentBuildTarget(site);
            if (next != null) next = next.forExisting(level.getBlockState(next.pos()));
            return next != null && next.itemId() != null && !next.itemId().isBlank() && TownStorage.countWarehouse(level, town, next.itemId()) <= 0 && TownStorage.countSite(level, site, next.itemId()) <= 0 && this.citizen.countItem(next.itemId()) <= 0 ? next.itemId() : null;
         } else {
            return (String)missing.keySet().iterator().next();
         }
      } else {
         return null;
      }
   }

   private BuildingInstance pickHaulSource(ServerLevel level, Town town) {
      for(BuildingInstance building : town.buildingList()) {
         BuildingType type = building.type();
         if (building.status == BuildingStatus.COMPLETE && type != null && !type.storage() && TownStorage.total(TownStorage.containersFor(level, building)) > 0) {
            return building;
         }
      }

      return null;
   }

   private SupplyRequest findSupplyRequest(Town town, UUID id) {
      if (town != null && id != null) {
         for(SupplyRequest req : town.supplyRequests) {
            if (id.equals(req.id)) {
               return req;
            }
         }

         return null;
      } else {
         return null;
      }
   }

   private boolean chooseMining(ServerLevel level, Town town) {
      SupplyRequest mineReq = SupplyBoard.findClaimed(town, this.citizen.getUUID());
      if (mineReq == null || mineReq.kind != SupplyRequest.Kind.MINE) {
         mineReq = SupplyBoard.claimNext(town, this.citizen.getUUID(), SupplyRequest.Kind.MINE);
      }

      if (mineReq != null) {
         this.supplyRequestId = mineReq.id;
         mineReq.status = SupplyRequest.Status.PRODUCING;
         if (this.citizen.countItem(mineReq.outputItem) >= mineReq.amount) {
            mineReq.status = SupplyRequest.Status.READY;
            return this.startDeposit(level, town, town.mine() != null ? town.mine() : town.warehouse());
         }
      }

      if (this.tripCount < 8 && this.inventoryCount() < 24) {
         BuildingInstance mine = town.mine();
         if (mine != null && mine.status == BuildingStatus.COMPLETE) {
            BlockPos ore = this.findMineTarget(level, town, mine);
            if (ore == null) {
               this.citizen.setActivity("矿场范围内暂无可挖矿石");
               this.decisionCooldown = 100;
               return false;
            } else {
               return this.startTravelToBlock(level, ore, CitizenGoal.BlockAction.MINE, "前往矿场挖掘");
            }
         } else {
            this.citizen.setActivity("没有已完工的矿场");
            this.decisionCooldown = 80;
            return false;
         }
      } else {
         if (mineReq != null && this.inventoryCount() > 0) {
            mineReq.status = SupplyRequest.Status.READY;
         }

         return this.startDeposit(level, town, town.mine());
      }
   }

   private boolean chooseLumber(ServerLevel level, Town town) {
      SupplyRequest chopReq = SupplyBoard.findClaimed(town, this.citizen.getUUID());
      if (chopReq == null || chopReq.kind != SupplyRequest.Kind.CHOP) {
         chopReq = SupplyBoard.claimNext(town, this.citizen.getUUID(), SupplyRequest.Kind.CHOP);
      }

      if (chopReq != null) {
         this.supplyRequestId = chopReq.id;
         chopReq.status = SupplyRequest.Status.PRODUCING;
         if (this.citizen.countItem(chopReq.outputItem) >= Math.min(16, chopReq.amount)) {
            chopReq.status = SupplyRequest.Status.READY;
            return this.startDeposit(level, town, town.lumberCamp() != null ? town.lumberCamp() : town.warehouse());
         }
      }

      if (this.tripCount >= Math.max(1, CivitasData.rules().maxLogsPerTrip())) {
         if (chopReq != null && this.inventoryCount() > 0) {
            chopReq.status = SupplyRequest.Status.READY;
         }

         return this.startDeposit(level, town, town.lumberCamp());
      } else {
         BuildingInstance camp = town.lumberCamp();
         if (camp != null && camp.status == BuildingStatus.COMPLETE) {
            String wanted = TownManager.wantedLogType(level, town);
            BlockPos log = this.findTreeLog(level, town, wanted);
            if (log == null) {
               TownStructures.ensureLumberGrove(level, town, camp);
               CitizenEntity var10000 = this.citizen;
               String var10001 = this.shortName(wanted);
               var10000.setActivity("附近没有需要的树木：" + var10001 + "，已补种树苗");
               this.decisionCooldown = 100;
               return false;
            } else {
               BlockAction var10003 = CitizenGoal.BlockAction.LUMBER;
               String var10004 = this.shortName(wanted);
               return this.startTravelToBlock(level, log, var10003, "前往伐木：" + var10004);
            }
         } else {
            this.citizen.setActivity("没有已完工的伐木场");
            this.decisionCooldown = 80;
            return false;
         }
      }
   }

   private int inventoryCount() {
      int count = 0;

      for(int i = 0; i < this.citizen.inventory().getContainerSize(); ++i) {
         count += this.citizen.inventory().getItem(i).getCount();
      }

      return count;
   }

   private boolean startDeposit(ServerLevel level, Town town, BuildingInstance preferred) {
      BuildingInstance warehouse = town.warehouse();
      BuildingInstance targetBuilding = preferred != null && !TownStorage.containersFor(level, preferred).isEmpty() ? preferred : warehouse;
      if (targetBuilding == null) {
         targetBuilding = town.townHall();
      }

      if (targetBuilding != null && this.startTravel(level, targetBuilding.corePos(), CitizenGoal.State.MOVING_DEPOSIT)) {
         this.targetBuilding = targetBuilding;
         this.citizen.setActivity("运回产出：" + this.citizen.carriedSummary());
         return true;
      } else {
         this.citizen.setActivity("没有可存放产出的箱子");
         this.decisionCooldown = 80;
         return false;
      }
   }

   private BlockPos findMineTarget(ServerLevel level, Town town, BuildingInstance mine) {
      BlockPos best = null;
      double bestDistance = Double.MAX_VALUE;

      for(int dx = -14; dx <= 14; ++dx) {
         for(int dz = -14; dz <= 14; ++dz) {
            for(int dy = -8; dy <= 5; ++dy) {
               BlockPos pos = mine.corePos().offset(dx, dy, dz);
               if (level.isLoaded(pos)) {
                  BlockState state = level.getBlockState(pos);
                  if (TownManager.isMineableOre(state) && !TownStructures.isProtectedMineBlock(state) && pos.getY() >= mine.originY - 2 && !this.insideAnyBuilding(town, pos)) {
                     double distance = pos.distSqr(this.citizen.blockPosition());
                     if (distance < bestDistance) {
                        bestDistance = distance;
                        best = pos;
                     }
                  }
               }
            }
         }
      }

      return best;
   }

   private BlockPos findTreeLog(ServerLevel level, Town town, String wanted) {
      ResourceLocation wantedId = ResourceLocation.tryParse(wanted);
      BuildingInstance camp = town.lumberCamp();
      BlockPos center = camp == null ? town.center : camp.corePos();
      BlockPos best = null;
      double bestDistance = Double.MAX_VALUE;

      for(int dx = -28; dx <= 28; ++dx) {
         for(int dz = -28; dz <= 28; ++dz) {
            for(int dy = -2; dy <= 12; ++dy) {
               BlockPos pos = center.offset(dx, dy, dz);
               if (level.isLoaded(pos)) {
                  BlockState state = level.getBlockState(pos);
                  if (TownManager.isLog(state) && !this.insideAnyBuilding(town, pos) && !TownManager.isLog(level.getBlockState(pos.below())) && (wantedId == null || wantedId.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock())))) {
                     double distance = pos.distSqr(this.citizen.blockPosition());
                     if (distance < bestDistance) {
                        bestDistance = distance;
                        best = pos;
                     }
                  }
               }
            }
         }
      }

      return best;
   }

   private boolean insideAnyBuilding(Town town, BlockPos pos) {
      for(BuildingInstance building : town.buildings.values()) {
         if (building.contains(pos)) {
            return true;
         }
      }

      return false;
   }

   private boolean chooseMerchant(ServerLevel level, Town town) {
      BuildingInstance warehouse = town.warehouse();
      BuildingInstance market = town.market();
      if (warehouse != null && market != null && market.status == BuildingStatus.COMPLETE) {
         if (!this.citizen.inventory().isEmpty()) {
            if (Banknotes.valueIn(List.of(this.citizen.inventory())) > 0) {
               if (this.startTravel(level, warehouse.corePos(), CitizenGoal.State.MOVING_MERCHANT_BANK)) {
                  this.citizen.setActivity("把货款送回仓库");
                  return true;
               }
            } else if (this.startTravel(level, market.corePos(), CitizenGoal.State.MOVING_MERCHANT_DROP)) {
               this.citizen.setActivity("把商品送到市场");
               return true;
            }
         }

         if (this.startTravel(level, warehouse.corePos(), CitizenGoal.State.MOVING_MERCHANT_PICKUP)) {
            this.citizen.setActivity("去仓库领取市场商品");
            return true;
         } else {
            return false;
         }
      } else {
         this.citizen.setActivity("缺少仓库或市场，无法经商");
         this.decisionCooldown = 100;
         return false;
      }
   }

   private boolean hasCargo(String itemId) {
      return this.citizen.countItem(itemId) > 0;
   }

   private boolean startTravelToBlock(ServerLevel level, BlockPos block, BlockAction action, String activity) {
      this.targetBlock = block;
      this.blockAction = action;
      BlockPos stand = this.findReachStand(level, block);
      if (stand == null) {
         stand = this.findStandNearBlock(level, block);
      }

      if (stand == null) {
         this.citizen.setActivity("找不到靠近目标方块的位置");
         this.decisionCooldown = 60;
         return false;
      } else {
         this.target = stand;
         this.state = CitizenGoal.State.MOVING_BLOCK;
         this.travelTicks = 0;
         this.progress.reset();
         this.lastPosition = this.citizen.position();
         this.beginMove(level, stand, CitizenGoal.State.MOVING_BLOCK);
         this.citizen.setActivity(activity);
         return true;
      }
   }

   private boolean startSupply(ServerLevel level, Town town, String itemId, BuildingInstance site) {
      if (itemId != null && !itemId.isBlank()) {
         MaterialGatherer.advanceInventory(this.citizen, itemId);
         if (this.citizen.countItem(itemId) > 0) {
            return false;
         } else {
            MaterialGatherer.SupplyPlan plan = MaterialGatherer.planSupply(this.citizen, itemId);
            if (plan.step() == MaterialGatherer.SupplyStep.CRAFT && itemId.equals(plan.actionItemId())
                  && this.makeInventoryRoom(level, site, itemId)) {
               return true;
            }
            if (plan.step() != MaterialGatherer.SupplyStep.SMELT || MaterialGatherer.hasFuel(this.citizen) || !this.startSupply(level, town, "minecraft:coal", site) && !this.startSupply(level, town, SitePlots.preferredPlanks(town), site)) {
               if (plan.step() == MaterialGatherer.SupplyStep.SMELT && !MaterialGatherer.nearBlock(this.citizen, Blocks.FURNACE, 8)) {
                  if (this.ensureStation(level, town, site, "minecraft:furnace", itemId)) {
                     return true;
                  }

                  if (this.citizen.countItem("minecraft:cobblestone") < 8) {
                     return this.startGather(level, town, "minecraft:cobblestone", "minecraft:cobblestone", site);
                  }
               }

               if (plan.step() == MaterialGatherer.SupplyStep.CRAFT && MaterialGatherer.needsCraftingTable(itemId) && !MaterialGatherer.nearBlock(this.citizen, Blocks.CRAFTING_TABLE, 6)) {
                  BlockPos table = CitizenTools.findCraftingTable(level, town, this.citizen, this::avoidedStation);
                  if (table != null) {
                     this.pendingBuildItem = itemId;
                     this.craftingTable = table;
                     this.craftRecipe = null;
                     if (this.startTravel(level, table, CitizenGoal.State.MOVING_CRAFT)) {
                        CitizenEntity var10000 = this.citizen;
                        String var10001 = this.shortName(itemId);
                        var10000.setActivity("走到工作台合成 " + var10001);
                        return true;
                     }
                  } else if (this.ensureStation(level, town, site, "minecraft:crafting_table", itemId)) {
                     return true;
                  }
               }

               if (plan.step() == MaterialGatherer.SupplyStep.HAVE || plan.step() == MaterialGatherer.SupplyStep.CRAFT || plan.step() == MaterialGatherer.SupplyStep.SMELT) {
                  int stepped = MaterialGatherer.advanceInventorySteps(this.citizen, itemId);
                  if (stepped == 2) {
                     this.decisionCooldown = 70;
                     CitizenEntity var9 = this.citizen;
                     String var10 = this.shortName(itemId);
                     var9.setActivity("熔炼中：" + var10);
                     return true;
                  }

                  if (this.citizen.countItem(itemId) > 0) {
                     return false;
                  }

                  plan = MaterialGatherer.planSupply(this.citizen, itemId);
               }

               String gatherId = plan.actionItemId() == null ? itemId : plan.actionItemId();
               return this.startGather(level, town, gatherId, itemId, site);
            } else {
               this.citizen.setActivity("寻找熔炼燃料");
               return true;
            }
         }
      } else {
         return false;
      }
   }

   private boolean assignSiteWork(ServerLevel level, Town town) {
      BuildingInstance site = this.pickConstruction(town);
      if (site != null && site.type() != null) {
         if (this.citizen.jobId() != null && this.citizen.jobId().contains("hauler") && !this.citizen.inventory().isEmpty() && this.chooseHaul(level, town)) {
            return true;
         } else if (!site.buildTasks.isEmpty() && !site.isOperational() && ConstructionManager.phaseHasWork(site)) {
            // Keep placing the open phase even when the full bill still lacks roof mats.
            return this.chooseBuildStep(level, town);
         } else {
            Map<String, Integer> bill = site.status == BuildingStatus.UPGRADING ? TownStructures.upgradeMaterials(site, Math.max(site.level + 1, site.upgradeTarget)) : site.type().buildMaterials();
            Map<String, Integer> missing = TownManager.missingMaterials(level, town, site, bill);
            if (missing.isEmpty()) {
               return this.chooseBuildStep(level, town);
            } else {
               String need = (String)missing.keySet().iterator().next();
               if (this.requestOrSupply(level, town, need, site)) {
                  return true;
               } else {
                  CitizenEntity var10000 = this.citizen;
                  String var10001 = site.typeName();
                  var10000.setActivity("为 " + var10001 + " 去备 " + this.shortName(need));
                  this.decisionCooldown = 20;
                  return true;
               }
            }
         }
      } else {
         return false;
      }
   }

   private boolean escapeHole(ServerLevel level) {
      BlockPos feet = this.citizen.blockPosition();
      BlockState under = level.getBlockState(feet.below());
      if (!under.isAir() && under.blocksMotion()) {
         return false;
      } else {
         BlockPos best = null;

         for(int dx = -2; dx <= 2; ++dx) {
            for(int dz = -2; dz <= 2; ++dz) {
               if (dx != 0 || dz != 0) {
                  for(int dy = 0; dy <= 2; ++dy) {
                     BlockPos stand = feet.offset(dx, dy, dz);
                     if (this.canStand(level, stand) && stand.getY() >= feet.getY() && (best == null || stand.getY() > best.getY())) {
                        best = stand;
                     }
                  }
               }
            }
         }

         if (best == null) {
            return false;
         } else {
            this.beginMove(level, best, CitizenGoal.State.MOVING_WANDER);
            this.citizen.setActivity("从坑里爬出来");
            return true;
         }
      }
   }

   private BlockPos nearestInReach(ServerLevel level, Town town, String itemId) {
      MaterialGatherer.Spec spec = MaterialGatherer.resolve(itemId);
      if (spec == null) {
         return null;
      } else {
         BlockPos feet = this.citizen.blockPosition();
         BlockPos best = null;
         double bestDist = Double.MAX_VALUE;

         for(int dx = -4; dx <= 4; ++dx) {
            for(int dy = -2; dy <= 2; ++dy) {
               for(int dz = -4; dz <= 4; ++dz) {
                  BlockPos pos = feet.offset(dx, dy, dz);
                  if (!this.ownFooting(pos) && !this.bannedGather(pos) && !TownStructures.gatherForbidden(level, town, pos) && MaterialGatherer.matchesGatherBlock(level.getBlockState(pos), spec, itemId) && CitizenBlocks.inReach(this.citizen, pos)) {
                     double dist = pos.distSqr(feet);
                     if (dist < bestDist) {
                        bestDist = dist;
                        best = pos;
                     }
                  }
               }
            }
         }

         return best;
      }
   }

   private boolean ownFooting(BlockPos pos) {
      BlockPos feet = this.citizen.blockPosition();
      return pos.equals(feet) || pos.equals(feet.below());
   }

   private void banGather(BlockPos pos) {
      if (pos != null && this.citizen.level() != null) {
         this.gatherBan.put(BlockPos.asLong(pos.getX(), 0, pos.getZ()), this.citizen.level().getGameTime() + 400L);
      }
   }

   private boolean bannedGather(BlockPos pos) {
      if (pos != null && this.citizen.level() != null) {
         Long until = (Long)this.gatherBan.get(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
         return until != null && until > this.citizen.level().getGameTime();
      } else {
         return false;
      }
   }

   private boolean startGather(ServerLevel level, Town town, String itemId, BuildingInstance site) {
      return this.startGather(level, town, itemId, itemId, site);
   }

   private boolean startGather(ServerLevel level, Town town, String gatherItemId, String neededItemId, BuildingInstance site) {
      MaterialGatherer.Spec spec = MaterialGatherer.resolve(gatherItemId);
      if (spec == null) {
         return false;
      } else {
         this.leafClears = 0;
         boolean bareHandLog = gatherItemId != null && (gatherItemId.endsWith("_log") || gatherItemId.endsWith("_stem"));
         if (!bareHandLog && !this.resolvingTool && spec.tool() != MaterialGatherer.ToolNeed.NONE && spec.tool() != MaterialGatherer.ToolNeed.SHOVEL) {
            CitizenTools.Kind kind = spec.tool() == MaterialGatherer.ToolNeed.AXE ? CitizenTools.Kind.AXE : CitizenTools.Kind.PICKAXE;
            if (!CitizenTools.holdingTool(this.citizen, kind)) {
               this.resolvingTool = true;

               try {
                  this.ensureTool(level, town, kind);
               } finally {
                  this.resolvingTool = false;
               }

               if (this.isMoving()) {
                  return true;
               }
            }
         }

         BlockPos hands = this.nearestInReach(level, town, gatherItemId);
         if (hands != null) {
            this.pendingBuildItem = neededItemId == null ? gatherItemId : neededItemId;
            this.targetBuilding = site;
            this.targetBlock = hands;
            this.beginBreak(level, hands, false);
            CitizenEntity var19 = this.citizen;
            String var21 = this.shortName(gatherItemId);
            var19.setActivity("采集 " + var21);
            return true;
         } else {
            BlockPos found = this.findNearestGather(level, town, gatherItemId, site);

            if (found != null && (this.bannedGather(found) || this.ownFooting(found))) {
               found = null;
            }

            if (found == null) {
               boolean scouting = this.startScout(level, town, gatherItemId, neededItemId, site);
               if (!scouting) {
                  this.debugLast = "gather:noscout:" + gatherItemId;
               }

               return scouting;
            } else {
               if (town != null) {
                  town.rememberScout(found);
               }

               this.scoutTries = 0;
               this.pendingBuildItem = neededItemId == null ? gatherItemId : neededItemId;
               this.targetBuilding = site;
               this.targetBlock = found;
               BlockPos stand = this.findStandNearBlock(level, found);
               if (stand == null) {
                  if (this.startDigDown(level, town, found, gatherItemId, neededItemId, site)) {
                     return true;
                  } else {
                     this.debugLast = "gather:nostand:" + gatherItemId;
                     this.banGather(found);
                     boolean scouting = this.startScout(level, town, gatherItemId, neededItemId, site);
                     if (!scouting) {
                        this.debugLast = "gather:nostand-noscout:" + gatherItemId;
                     }

                     return scouting;
                  }
               } else {
                  this.target = stand;
                  this.state = CitizenGoal.State.MOVING_GATHER;
                  this.travelTicks = 0;
                  this.progress.reset();
                  this.lastPosition = this.citizen.position();
                  this.beginMove(level, stand, CitizenGoal.State.MOVING_GATHER);
                  if (neededItemId != null && !neededItemId.equals(gatherItemId)) {
                     CitizenEntity var18 = this.citizen;
                     String var20 = this.shortName(neededItemId);
                     var18.setActivity("补给 " + var20 + " ← 采 " + this.shortName(gatherItemId));
                  } else {
                     CitizenEntity var10000 = this.citizen;
                     String var10001 = this.shortName(gatherItemId);
                     var10000.setActivity("野外采集 " + var10001);
                  }

                  return true;
               }
            }
         }
      }
   }

   private boolean startDigDown(ServerLevel level, Town town, BlockPos found, String gatherItemId, String neededItemId, BuildingInstance site) {
      if (found != null && CitizenTools.holdingTool(this.citizen, CitizenTools.Kind.PICKAXE)) {
         BlockState at = level.getBlockState(found);
         if (!at.isAir() && !at.canBeReplaced() && this.stairTerrain(at) && level.getBlockEntity(found) == null) {
            List<BlockPos> plan = this.digPlanFromHere(level, this.citizen.blockPosition(), found);
            if (plan.isEmpty()) {
               String var11 = this.shortName(gatherItemId);
               debugDig = "noplan:" + var11 + "@" + found.toShortString() + ":feet=" + this.citizen.blockPosition().toShortString() + ":why=" + this.digWhy;
               return false;
            } else {
               this.digBlocks = plan;
               this.digIndex = 0;
               this.digTarget = found;
               this.pendingBuildItem = neededItemId == null ? gatherItemId : neededItemId;
               this.targetBuilding = site;
               String var10001 = this.shortName(gatherItemId);
               this.debugLast = "dig:" + var10001;
               int var9 = plan.size();
               debugDig = "plan:" + var9 + ":pairs=" + this.digPairs + ":start:" + ((BlockPos)plan.get(0)).toShortString();
               CitizenEntity var10 = this.citizen;
               var10001 = this.shortName(gatherItemId);
               var10.setActivity("挖阶梯下去采 " + var10001);
               this.continueDig(level, town);
               return true;
            }
         } else {
            debugDig = "badblock:" + gatherItemId + ":" + String.valueOf(at.getBlock());
            return false;
         }
      } else {
         String var10000 = this.shortName(gatherItemId);
         debugDig = "enter:" + var10000 + (CitizenTools.holdingTool(this.citizen, CitizenTools.Kind.PICKAXE) ? "" : ":nopick");
         return false;
      }
   }

   private List digPlanFromHere(ServerLevel level, BlockPos startFeet, BlockPos found) {
      List<BlockPos> blocks = new ArrayList();
      List<BlockPos> stands = new ArrayList();
      this.digWhy = "start";
      this.digPairs = 0;
      this.digStands = stands;
      if (found.getY() > startFeet.getY()) {
         this.digWhy = "target-above";
         return blocks;
      } else if (Math.abs(found.getX() - startFeet.getX()) + Math.abs(found.getZ() - startFeet.getZ()) > 24) {
         this.digWhy = "too-far";
         return blocks;
      } else {
         BlockPos cur = startFeet;
         int guard = 0;

         while(true) {
            if (cur.getY() > found.getY() && guard++ < 24) {
               int remX = found.getX() - cur.getX();
               int remZ = found.getZ() - cur.getZ();
               if (remX == 0 && remZ == 0) {
                  if (!this.diggable(level, cur.below()) || !this.solidGround(level, cur.below(2))) {
                     this.digWhy = "stair-blocked-vertical@" + cur.toShortString();
                     return List.of();
                  }

                  this.addDig(level, blocks, stands, cur.below(), cur);
                  ++this.digPairs;
                  cur = cur.below();
                  continue;
               }

               int dx = 0;
               int dz = 0;
               if (Math.abs(remX) >= Math.abs(remZ)) {
                  dx = Integer.signum(remX);
               } else {
                  dz = Integer.signum(remZ);
               }

               BlockPos next = cur.offset(dx, 0, dz);
               BlockPos low = next.atY(cur.getY() - 1);
               BlockPos high = next.atY(cur.getY());
               if (this.diggable(level, low) && this.diggable(level, high) && this.solidGround(level, next.atY(cur.getY() - 2))) {
                  this.addDig(level, blocks, stands, high, cur);
                  this.addDig(level, blocks, stands, low, cur);
                  ++this.digPairs;
                  cur = next.atY(cur.getY() - 1);
                  continue;
               }

               this.digWhy = "stair-blocked:" + (this.diggable(level, low) ? "" : "low=" + level.getBlockState(low).getBlock()) + "/" + (this.diggable(level, high) ? "" : "high=" + level.getBlockState(high).getBlock()) + "/" + (this.solidGround(level, next.atY(cur.getY() - 2)) ? "" : "noground") + "@" + next.toShortString();
               return List.of();
            }

            BlockPos next;
            for(int var14 = 0; (cur.getX() != found.getX() || cur.getZ() != found.getZ()) && var14++ < 24; cur = next) {
               int dx = Integer.compare(found.getX(), cur.getX());
               int dz = Integer.compare(found.getZ(), cur.getZ());
               next = dx != 0 ? cur.offset(dx, 0, 0) : cur.offset(0, 0, dz);
               BlockPos high = next.above();
               if (!this.diggable(level, next) || !this.diggable(level, high) || !this.solidGround(level, next.below())) {
                  this.digWhy = "tunnel-blocked@" + next.toShortString();
                  return List.of();
               }

               this.addDig(level, blocks, stands, next, next.below());
               this.addDig(level, blocks, stands, high, next);
            }

            if (!this.diggable(level, found)) {
               this.digWhy = "found-not-diggable";
               return List.of();
            }

            this.addDig(level, blocks, stands, found, cur);
            BlockPos above = found.above();
            if (!level.getBlockState(above).isAir() && !level.getBlockState(above).canBeReplaced()) {
               if (!this.diggable(level, above)) {
                  this.digWhy = "above-not-diggable";
                  return List.of();
               }

               this.addDig(level, blocks, stands, above, cur);
            }

            this.digWhy = "ok:" + blocks.size();
            return blocks;
         }
      }
   }

   private void addDig(ServerLevel level, List<BlockPos> blocks, List<BlockPos> stands, BlockPos pos, BlockPos stand) {
      BlockState state = level.getBlockState(pos);
      if (!state.isAir() && !state.canBeReplaced() && level.getBlockEntity(pos) == null) {
         blocks.add(pos);
         stands.add(stand);
      }
   }

   private boolean diggable(ServerLevel level, BlockPos pos) {
      if (level.getBlockEntity(pos) != null) {
         return false;
      } else {
         BlockState state = level.getBlockState(pos);
         return state.isAir() || state.canBeReplaced() || this.stairTerrain(state);
      }
   }

   private boolean solidGround(ServerLevel level, BlockPos pos) {
      BlockState state = level.getBlockState(pos);
      return !state.isAir() && !state.canBeReplaced() && !(state.getBlock() instanceof DoorBlock);
   }

   private boolean stairTerrain(BlockState state) {
      Block block = state.getBlock();
      return block == Blocks.DIRT || block == Blocks.GRASS_BLOCK || block == Blocks.COARSE_DIRT || block == Blocks.ROOTED_DIRT || block == Blocks.PODZOL || block == Blocks.MYCELIUM || block == Blocks.STONE || block == Blocks.ANDESITE || block == Blocks.DIORITE || block == Blocks.GRANITE || block == Blocks.DEEPSLATE || block == Blocks.TUFF || block == Blocks.GRAVEL || block == Blocks.SAND || block == Blocks.RED_SAND || block == Blocks.CLAY || block == Blocks.SNOW_BLOCK || block == Blocks.MUD || block == Blocks.MOSS_BLOCK || block == Blocks.SHORT_GRASS || block == Blocks.TALL_GRASS || block == Blocks.FERN || block == Blocks.LARGE_FERN || block == Blocks.DEAD_BUSH || block == Blocks.SNOW;
   }

   private boolean startTravel(ServerLevel level, BlockPos core, State nextState) {
      // Remember the actual block. Navigation targets an adjacent standing position.
      this.stationTarget = nextState == State.MOVING_SLEEP || nextState == State.MOVING_CRAFT ? core.immutable() : null;
      BlockPos stand = this.findStandNear(level, core);
      if (stand == null) {
         stand = core;
      }

      return this.beginMove(level, stand, nextState);
   }

   private boolean beginMove(ServerLevel level, BlockPos stand, State nextState) {
      this.target = stand;
      this.state = nextState;
      this.travelTicks = 0;
      this.progress.reset();
      this.triedSidestep = false;
      this.lastPosition = this.citizen.position();
      this.bestDistance = Double.MAX_VALUE;
      this.bestDistanceTick = 0;
      this.repath(level);
      return true;
   }

   // A worker touching a narrow fence can have its feet in the fence's block
   // without intersecting the fence itself. Step back on the same side before
   // asking navigation for a new path. Never cross the fence or jump a gap.
   boolean stepOffFenceEdge(ServerLevel level) {
      BlockPos feet = this.citizen.blockPosition();
      Block obstacle = level.getBlockState(feet).getBlock();
      if (!(obstacle instanceof FenceBlock || obstacle instanceof WallBlock)) return false;
      double x = this.citizen.getX();
      double z = this.citizen.getZ();
      for (Direction dir : Direction.Plane.HORIZONTAL) {
         BlockPos next = feet.relative(dir);
         double dx = next.getX() + 0.5 - x;
         double dz = next.getZ() + 0.5 - z;
         if (dx * dx + dz * dz > 1.0 || !this.canStand(level, next)
               || !level.noCollision(this.citizen, this.citizen.getBoundingBox().expandTowards(dx, 0, dz))) {
            continue;
         }
         this.citizen.getNavigation().stop();
         this.citizen.getMoveControl().setWantedPosition(x + dx, next.getY(), z + dz, 0.85);
         this.debugLast = "fence-exit:" + next.toShortString();
         return true;
      }
      return false;
   }

   private void repath(ServerLevel level) {
      if (this.target != null) {
         this.clearSoftBlockers(level);
         BlockPos step = this.approachPoint(level, this.target);
         double speed = this.citizen.energy() > 20 ? 1.12 : 0.55;
         this.citizen.setSprinting(this.citizen.energy() > 20);
         boolean started = this.citizen.getNavigation().moveTo((double)step.getX() + (double)0.5F, (double)step.getY(), (double)step.getZ() + (double)0.5F, speed);
         Path path = this.citizen.getNavigation().getPath();
         if (!started || path == null || path.getNodeCount() <= 1) {
            double gap = this.citizen.distanceToSqr((double)step.getX() + (double)0.5F, (double)step.getY(), (double)step.getZ() + (double)0.5F);
            if (gap > 0.7) {
               this.citizen.getMoveControl().setWantedPosition((double)step.getX() + (double)0.5F, (double)step.getY(), (double)step.getZ() + (double)0.5F, speed);
            }
         }

      }
   }

   /** Smoke helper: pretend the worker is walking a build stand inside {@code site}. */
   void forceBuildTravel(BuildingInstance site, BlockPos stand) {
      this.targetBuilding = site;
      this.target = stand;
      this.state = State.MOVING_BUILD_STEP;
      this.buildTarget = null;
   }

   /**
    * When a builder is outside the plot margin and the stand (or cell) is inside,
    * walk to the perimeter exit first so straight chords do not skate along the fence.
    */
   BlockPos siteEntranceWaypoint(ServerLevel level, BlockPos goal) {
      if (this.state != State.MOVING_BUILD_STEP && this.state != State.MOVING_BUILD_FETCH
            && this.state != State.MOVING_SITE_PULL) {
         return null;
      }
      BuildingInstance site = this.targetBuilding;
      if (site == null || site.type() == null || goal == null) {
         return null;
      }
      BlockPos feet = this.citizen.blockPosition();
      if (SitePlots.marginContains(site, feet.getX(), feet.getZ())) {
         return null;
      }
      boolean goalInside = SitePlots.marginContains(site, goal.getX(), goal.getZ());
      if (!goalInside && this.buildTarget != null) {
         BlockPos cell = this.buildTarget.pos();
         goalInside = SitePlots.marginContains(site, cell.getX(), cell.getZ());
      }
      if (!goalInside) {
         return null;
      }
      BlockPos outside = SitePlots.outsideEntrance(site);
      int y = TownStructures.surfaceY(level, outside.getX(), outside.getZ());
      BlockPos gate = new BlockPos(outside.getX(), y, outside.getZ());
      if (Math.abs(feet.getX() - gate.getX()) <= 2 && Math.abs(feet.getZ() - gate.getZ()) <= 2) {
         return null;
      }
      BlockPos stand = this.findStand(level, gate, 2, -2, false);
      return stand == null ? gate : stand;
   }

   /** Route out of completed fenced plots before taking a long chord to another site. */
   BlockPos plotWaypoint(ServerLevel level, Town town, BlockPos goal) {
      if (town == null) return null;
      BlockPos feet = this.citizen.blockPosition();
      for (BuildingInstance plot : town.buildings.values()) {
         if (!plot.isOperational() || plot.ringPosts.isEmpty() || plot.type() == null) continue;
         boolean inside = SitePlots.marginContains(plot, feet.getX(), feet.getZ());
         if (inside == SitePlots.marginContains(plot, goal.getX(), goal.getZ())) continue;
         BlockPos gap = SitePlots.perimeterEntrance(plot);
         Direction outward = TownStructures.doorFacing(plot.facing);
         for (int dy = -3; dy <= 3; dy++) {
            BlockPos gate = gap.above(dy);
            if (!level.hasChunkAt(gate) || !(level.getBlockState(gate).getBlock() instanceof FenceGateBlock)) continue;
            BlockPos approach = gate.relative(inside ? outward.getOpposite() : outward);
            BlockPos across = gate.relative(inside ? outward : outward.getOpposite());
            if (feet.distSqr(gate) <= 5) {
               BlockPos through = across.relative(inside ? outward : outward.getOpposite());
               if (this.canStand(level, across) && this.canStand(level, through)) return through;
               if (this.canStand(level, across)) return across;
               continue;
            }
            if (this.canStand(level, approach)) return approach;
         }
      }
      return null;
   }

   private BlockPos approachPoint(ServerLevel level, BlockPos goal) {
      BlockPos plotGate = this.plotWaypoint(level, this.citizen.town(), goal);
      if (plotGate != null) {
         this.debugLast = "plot-gate:" + plotGate.toShortString();
         if (this.citizen.blockPosition().distSqr(plotGate) < 24 * 24) return plotGate;
         goal = plotGate;
      }
      if (plotGate == null && this.targetBuilding != null
            && (this.state == State.MOVING_BUILD_STEP || this.state == State.MOVING_BLOCK && this.targetBlock == null)) {
         BlockPos way = this.targetBuilding.ramp.waypoint(level, this.citizen.blockPosition(), goal);
         if (way != null && !way.equals(this.citizen.blockPosition())) {
            this.debugLast = "ramp-stage:" + way.toShortString();
            return way;
         }
      }
      BlockPos viaGate = plotGate == null ? this.siteEntranceWaypoint(level, goal) : null;
      if (viaGate != null) {
         goal = viaGate;
         this.debugLast = "gate:" + viaGate.toShortString();
      }
      double dx = (double)goal.getX() + (double)0.5F - this.citizen.getX();
      double dz = (double)goal.getZ() + (double)0.5F - this.citizen.getZ();
      double dist = Math.sqrt(dx * dx + dz * dz);
      if (dist < (double)16.0F) {
         return goal;
      } else {
         double scale = (double)12.0F / dist;
         int x = (int)Math.round(this.citizen.getX() + dx * scale);
         int z = (int)Math.round(this.citizen.getZ() + dz * scale);
         BlockPos road = this.nearbyRoad(level, x, z);
         if (road != null) {
            x = road.getX();
            z = road.getZ();
         }

         int y = TownStructures.surfaceY(level, x, z);
         BlockPos stand = this.findStand(level, new BlockPos(x, y, z), 2, -3, false);
         return stand == null ? new BlockPos(x, y, z) : stand;
      }
   }

   private void tickTravel(ServerLevel level, Town town) {
      if (this.target == null) {
         this.state = CitizenGoal.State.IDLE;
      } else {
         if (this.state == State.MOVING_BUILD_STEP && this.travelTicks % 10 == 0
               && !this.checkBuildTarget(level, town)) return;
         // Once close enough for exact routing, drop a geometric long-haul stand
         // that the navigator cannot actually finish on.
         if (this.state == State.MOVING_BUILD_STEP && this.plannedPad != null
               && CitizenBlocks.inReach(this.citizen, this.plannedPad)) {
            if (!this.checkBuildTarget(level, town)) return;
            BlockPos pad = this.plannedPad;
            this.plannedPad = null;
            BlockPos goal = this.buildTarget.pos();
            if (!CitizenBlocks.inReach(this.citizen, goal) && this.validStep(level, pad, goal)) {
               String fill = this.stepMaterial();
               if (fill != null) {
                  Block block = fill.equals("minecraft:dirt") ? Blocks.DIRT : Blocks.COBBLESTONE;
                  this.placeClimbBlock(level, pad, fill, block.defaultBlockState(), "搭设施工台阶");
               }
            }
            BlockPos work = this.findReachStand(level, goal, true);
            if (work == null) this.giveUpStep(level, town, "施工台阶不可达");
            else this.beginMove(level, work, State.MOVING_BUILD_STEP);
            return;
         }
         if (this.state == State.MOVING_BUILD_STEP && this.buildTarget != null && this.travelTicks % 40 == 0
               && this.citizen.blockPosition().distSqr(this.buildTarget.pos()) <= 24 * 24) {
            boolean standOk = false;
            if (this.target != null) {
               if (this.target.equals(this.citizen.blockPosition())) {
                  standOk = CitizenBlocks.inReach(this.citizen, this.buildTarget.pos());
               } else {
                  Path toStand = this.citizen.getNavigation().createPath(this.target, 0);
                  standOk = toStand != null && toStand.getEndNode() != null
                        && toStand.getEndNode().asBlockPos().equals(this.target);
               }
            }
            if (!standOk) {
               BlockPos better = this.findReachStand(level, this.buildTarget.pos(), true);
               if (better == null && this.startRamp(level, town, this.targetBuilding, this.buildTarget.pos())) return;
               if (better != null && !better.equals(this.target)) {
                  this.target = better;
                  this.progress.reset();
                  this.repath(level);
                  return;
               }
            }
         }
         boolean fetching = this.state == CitizenGoal.State.MOVING_BUILD_FETCH;
         if (fetching) {
            if (this.fetchSource == null || !this.fetchSource.matches(TownStorage.containerAt(level, this.fetchSource.pos()))) {
               this.abandonBuildFetch("取货容器已失效");
               return;
            }

            if (CitizenBlocks.inReach(this.citizen, this.fetchSource.pos())) {
               this.citizen.getNavigation().stop();
               this.arrive(level, town);
               return;
            }

            if (this.travelTicks % 10 == 0) {
               if (this.targetBuilding == null || town.buildings.get(this.targetBuilding.id) != this.targetBuilding || !FetchPlanner.stillNeeded(this.targetBuilding, this.citizen.getUUID(), this.pendingBuildItem, level.getGameTime(), this.fetchSource)) {
                  this.abandonBuildFetch("取料任务或库存已变化，重新安排");
                  return;
               }

               if (this.travelTicks >= 400) {
                  this.skipFetchSource(level);
                  return;
               }

               if (this.citizen.distanceToSqr(Vec3.atCenterOf(this.fetchSource.pos())) <= (double)64.0F) {
                  // A path can finish beside a wall with the chest still hidden.
                  // Try the next stand before deferring the entire source.
                  if (this.progress.stuckTicks() >= 20 && this.citizen.getNavigation().isDone()) {
                     this.standBan.put(this.target.asLong(), level.getGameTime() + 80L);
                  }
                  BlockPos stand = this.findFetchStand(level, this.fetchSource.pos());
                  if (stand == null) {
                     this.skipFetchSource(level);
                     return;
                  }

                  if (!stand.equals(this.target)) {
                     this.target = stand;
                     this.progress.reset();
                     this.bestDistance = Double.MAX_VALUE;
                     this.bestDistanceTick = this.travelTicks;
                     this.repath(level);
                  }
               }
            }
         }

         double distance = this.citizen.distanceToSqr((double)this.target.getX() + (double)0.5F, (double)this.target.getY(), (double)this.target.getZ() + (double)0.5F);
         boolean preciseWalk = this.state == State.MOVING_BLOCK && this.blockAction == null && this.targetBlock == null;
         boolean closeEnough = (!preciseWalk || this.target.equals(this.citizen.blockPosition())) && !fetching && this.state != CitizenGoal.State.MOVING_BUILD_STEP && this.state != CitizenGoal.State.MOVING_PICKUP && this.state != CitizenGoal.State.MOVING_SITE_PULL && distance <= (double)9.0F;
         boolean nearPickup = this.state == CitizenGoal.State.MOVING_PICKUP && this.citizen.distanceToSqr((double)this.target.getX() + (double)0.5F, (double)this.target.getY(), (double)this.target.getZ() + (double)0.5F) <= (double)2.25F;
         boolean nearBuild = this.state == CitizenGoal.State.MOVING_BUILD_STEP && this.buildTarget != null && CitizenBlocks.inReach(this.citizen, this.buildTarget.pos());
         boolean nearGather = (this.state == CitizenGoal.State.MOVING_GATHER || this.state == CitizenGoal.State.MOVING_BLOCK) && this.targetBlock != null && this.citizen.distanceToSqr(Vec3.atCenterOf(this.targetBlock)) <= (double)20.0F;
         BlockPos pullChest = this.state == State.MOVING_SITE_PULL && this.siteTransfer != null
               ? this.siteTransfer.pos() : null;
         if (this.state == State.MOVING_SITE_PULL && (pullChest == null || this.targetBuilding == null
               || town.buildings.get(this.targetBuilding.id) != this.targetBuilding
               || !TownStorage.currentSiteSlot(level, this.targetBuilding, this.siteTransfer))) {
            this.siteTransfer = null;
            this.returningForSpace = false;
            this.abandonBuildFetch("工地箱已变化，重新安排");
            return;
         }
         boolean nearSitePull = pullChest != null && CitizenBlocks.inReach(this.citizen, pullChest);
         if (this.state == State.MOVING_SITE_PULL && this.returningForSpace && !nearSitePull) {
            if (pullChest == null || this.travelTicks >= 400 || this.progress.stuckTicks() >= 60) {
               this.returningForSpace = false;
               this.abandonBuildFetch("工地箱暂时够不到，稍后再试");
               return;
            }
            if (this.target.equals(pullChest) && this.citizen.blockPosition().distSqr(pullChest) < 256
                  && this.travelTicks % 10 == 0) {
               BlockPos stand = this.findReachStand(level, pullChest);
               if (stand != null) {
                  this.target = stand;
                  this.repath(level);
               }
            }
         }
         if (!closeEnough && !nearBuild && !nearGather && !nearPickup && !nearSitePull) {
            ++this.travelTicks;
            if (this.progress.stuckTicks() >= 20 && this.travelTicks % 20 != 0 && this.stepOffFenceEdge(level)) {
               return;
            }
            if (this.citizen.horizontalCollision) {
               this.clearSoftBlockers(level);
               this.citizen.getJumpControl().jump();
            }

            if (this.travelTicks % 20 == 0) {
               int walkLimit = this.state == CitizenGoal.State.MOVING_PICKUP ? 320 : 900;
               if (this.travelTicks > walkLimit) {
                  this.fail("寻路超时");
                  return;
               }

               double moved = this.citizen.position().distanceToSqr(this.lastPosition);
               this.lastPosition = this.citizen.position();
               double toTarget = Math.sqrt(this.citizen.distanceToSqr((double)this.target.getX() + (double)0.5F, (double)this.target.getY(), (double)this.target.getZ() + (double)0.5F));
               if (this.bestDistance == Double.MAX_VALUE || toTarget < this.bestDistance - (double)1.0F) {
                  this.bestDistance = toTarget;
                  this.bestDistanceTick = this.travelTicks;
               }

               boolean noNetProgress = this.travelTicks - this.bestDistanceTick >= 60;
               boolean stalled = moved < 0.16 || noNetProgress;
               if (stalled) {
                  this.clearSoftBlockers(level);
               }

               boolean retryTarget = fetching || this.state == CitizenGoal.State.MOVING_GATHER || this.state == CitizenGoal.State.MOVING_BLOCK || this.state == CitizenGoal.State.MOVING_BUILD_STEP || this.state == CitizenGoal.State.MOVING_SCOUT || this.state == CitizenGoal.State.MOVING_DIG;
               if (stalled && this.progress.stuckTicks() >= 20 && (this.state == CitizenGoal.State.MOVING_SLEEP || this.state == CitizenGoal.State.MOVING_CRAFT)) {
                   BlockPos blocked = this.stationTarget;
                   long now = level.getGameTime();
                   this.avoidedStations.values().removeIf(until -> until <= now);
                   if (blocked != null) {
                      this.avoidedStations.put(blocked, now + 2400L);
                   }
                   this.citizen.getNavigation().stop();
                   if (this.state == CitizenGoal.State.MOVING_SLEEP) {
                      this.sleepBed = null;
                      this.releaseClaims(town);
                      this.state = CitizenGoal.State.SLEEPING;
                      this.actionTicks = 100;
                      this.debugLast = "sleep-unreach:" + (blocked == null ? "-" : blocked.toShortString());
                      this.citizen.setActivity("床被墙挡住，就地休息");
                   } else {
                      this.craftingTable = null;
                      this.craftRecipe = null;
                      this.state = CitizenGoal.State.IDLE;
                      this.decisionCooldown = 120;
                      this.debugLast = "table-unreach:" + (blocked == null ? "-" : blocked.toShortString());
                      this.citizen.setActivity("工作台被挡住，先去做别的");
                   }

                   return;
                }

                switch (this.progress.sample(stalled, retryTarget)) {
                  case SIDESTEP:
                     if (this.trySidestep(level)) {
                        return;
                     }
                     break;
                  case REPATH:
                     this.repath(level);
                     return;
                  case RETRY_TARGET:
                     if (fetching) {
                        this.skipFetchSource(level);
                        return;
                     }

                     BlockPos var10000;
                     switch (this.state.ordinal()) {
                        case 14:
                           var10000 = this.buildTarget == null ? null : this.buildTarget.pos();
                           break;
                        case 23:
                        case 24:
                           var10000 = null;
                           break;
                        default:
                           var10000 = this.targetBlock;
                     }

                     BlockPos block = var10000;
                     if (block == null || !this.approachBlock(level, block, this.state)) {
                        this.giveUpStep(level, town, "走了半天没靠近，先放下这个目标");
                     }

                     return;
                  case CONTINUE:
               }
            }

            boolean navDone = this.citizen.getNavigation().isDone();
            if (this.travelTicks % 40 == 0 || navDone) {
               this.repath(level);
            }

         } else {
            this.citizen.getNavigation().stop();
            this.arrive(level, town);
         }
      }
   }

   private void arrive(ServerLevel level, Town town) {
      if (this.state == State.MOVING_BUILD_STEP && !this.checkBuildTarget(level, town)) return;
      if (this.clearingBlock && this.buildTarget != null && this.buildTarget.doorLower() && this.targetBuilding != null) {
         BlockPos above = this.buildTarget.pos().above();
         BlockState upper = level.getBlockState(above);
         if (!upper.isAir() && !upper.canBeReplaced() && !(upper.getBlock() instanceof DoorBlock)) {
            this.beginBreak(level, above, true);
            return;
         }
      }

      switch (this.state.ordinal()) {
         case 1:
            this.eatAtDestination(level, town);
            break;
         case 2:
         case 4:
         case 6:
         case 10:
         case 11:
         default:
            this.state = CitizenGoal.State.IDLE;
            break;
         case 3:
            this.releaseClaims(town);
            this.state = CitizenGoal.State.SLEEPING;
            this.actionTicks = 0;
            this.citizen.getNavigation().stop();
            if (this.sleepBed != null && level.getBlockState(this.sleepBed).getBlock() instanceof BedBlock) {
               try {
                  this.citizen.startSleeping(this.sleepBed);
                  this.citizen.setActivity("睡在床上");
               } catch (Exception var12) {
                  this.citizen.setActivity("在床边休息");
               }
            } else {
               this.citizen.setActivity("睡觉中");
            }
            break;
         case 5:
            if (this.targetBuilding == null) {
               this.state = CitizenGoal.State.IDLE;
               return;
            }

            this.state = CitizenGoal.State.WORKING;
            this.workCooldown = 0;
            break;
         case 7:
            if (this.targetBuilding == null) {
               this.state = CitizenGoal.State.IDLE;
               return;
            }

            SupplyRequest pickupReq = this.findSupplyRequest(town, this.supplyRequestId);
            int total = 0;

            for(Container container : TownStorage.containersFor(level, this.targetBuilding)) {
               for(int i = 0; i < container.getContainerSize(); ++i) {
                  ItemStack stack = container.getItem(i);
                  if (!stack.isEmpty()) {
                     if (pickupReq != null && pickupReq.outputItem != null) {
                        ResourceLocation sid = BuiltInRegistries.ITEM.getKey(stack.getItem());
                        if (sid == null || !pickupReq.outputItem.equals(sid.toString())) {
                           continue;
                        }
                     }

                     ItemStack taken = container.removeItem(i, stack.getCount());
                     container.setChanged();
                     ItemStack leftover = this.citizen.addItem(taken);
                     if (!leftover.isEmpty()) {
                        TownStorage.insert(List.of(container), leftover);
                     }

                     total += taken.getCount() - leftover.getCount();
                     if (this.inventoryCount() >= 32) {
                        break;
                     }
                  }
               }

               if (this.inventoryCount() >= 32) {
                  break;
               }
            }

            if (total > 0) {
               TownManager.addContribution(town, this.citizen, total);
            }

            if (pickupReq != null && total > 0) {
               pickupReq.status = SupplyRequest.Status.DONE;
            }

            this.supplyDeliverToWorkplace = false;
            if (!this.deliverCarried(level, town)) {
               this.citizen.setActivity("没有可用仓库或工地箱，货物暂存在身上");
               this.state = CitizenGoal.State.IDLE;
            }
            break;
         case 8: {
            int movedTotal = 0;
            List<Container> dest;
            if (this.deliverToSite) {
               dest = this.targetBuilding != null && town.buildings.get(this.targetBuilding.id) == this.targetBuilding
                     ? this.reachableSiteChests(level, this.targetBuilding) : List.of();
            } else if (this.supplyDeliverToWorkplace && this.targetBuilding != null) {
               dest = TownStorage.containersFor(level, this.targetBuilding);
            } else {
               dest = TownStorage.warehouseContainers(level, town);
            }

            for(int i = 0; i < this.citizen.inventory().getContainerSize(); ++i) {
               ItemStack stack = this.citizen.inventory().getItem(i);
               if (!stack.isEmpty() && !CitizenEntity.isReserved(stack)) {
                  ItemStack taken = this.citizen.inventory().removeItem(i, stack.getCount());
                  int leftover = TownStorage.insert(dest, taken);
                  if (leftover > 0) {
                     this.citizen.inventory().setItem(i, taken.copyWithCount(leftover));
                  }

                  movedTotal += taken.getCount() - leftover;
               }
            }

            if (movedTotal > 0) {
               TownManager.addContribution(town, this.citizen, movedTotal);
            }

            if (this.supplyDeliverToWorkplace) {
               SupplyRequest req = this.findSupplyRequest(town, this.supplyRequestId);
               if (req != null) {
                  req.status = SupplyRequest.Status.PRODUCING;
               }

               this.citizen.setActivity("已送达工位原料 ×" + movedTotal);
               this.supplyDeliverToWorkplace = false;
               this.deliverToSite = false;
               this.supplyRequestId = null;
            } else {
               this.citizen.setActivity(this.deliverToSite
                     ? (movedTotal > 0 ? "已送到工地箱 ×" + movedTotal : "工地箱不可用，货物留在背包")
                     : "已完成一次搬运");
               this.deliverToSite = false;
               this.supplyRequestId = null;
            }

            TownManager.markDirty(level);
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 40;
            break;
         }
         case 9:
            this.state = CitizenGoal.State.WANDERING;
            this.actionTicks = 60 + this.random.nextInt(100);
            if (this.restOnNearbyBench(level)) {
               this.citizen.setActivity("坐在广场休息");
               this.citizen.adjustSatisfaction(1);
            } else if (this.nearLectern(level)) {
               this.citizen.setActivity("查看告示");
               this.citizen.adjustSatisfaction(1);
            } else if (this.nearMarket(level, town)) {
               this.citizen.setActivity("逛市场");
               this.citizen.adjustSatisfaction(1);
            } else if (this.nearPlayer(level)) {
               this.citizen.setActivity("向路人问好");
               this.citizen.adjustSatisfaction(1);
            } else if (this.nearScarecrow(level)) {
               this.citizen.setActivity("看看稻草人");
               this.citizen.adjustSatisfaction(1);
            } else {
               this.citizen.setActivity(this.preferStreet(level, this.citizen.blockPosition()) ? "沿街散步" : "在城镇内闲逛");
            }
            break;
         case 12:
            if (this.craftRecipe == null || this.craftingTable == null) {
               this.state = CitizenGoal.State.IDLE;
               return;
            }

            if (!CitizenTools.withdrawIngredients(level, town, this.citizen, this.craftRecipe)) {
               this.citizen.setActivity("仓库材料不足，无法合成工具");
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 100;
               return;
            }

            if (this.startTravel(level, this.craftingTable, CitizenGoal.State.MOVING_CRAFT)) {
               this.citizen.setActivity("材料已取，前往工作台");
            } else {
               this.state = CitizenGoal.State.IDLE;
            }
            break;
         case 13:
            if (this.craftRecipe == null) {
               if (this.pendingBuildItem != null) {
                  int stepped = MaterialGatherer.advanceInventorySteps(this.citizen, this.pendingBuildItem);
                  if (stepped == 2) {
                     this.decisionCooldown = 70;
                     this.citizen.setActivity("在工作台旁熔炼 " + this.shortName(this.pendingBuildItem));
                  } else {
                     this.citizen.setActivity("在工作台处理 " + this.shortName(this.pendingBuildItem));
                  }
               }

               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 10;
               return;
            }

            if (this.citizen.distanceToSqr(Vec3.atCenterOf(this.craftingTable)) > (double)64.0F) {
               this.citizen.setActivity("距离工作台太远");
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 40;
               return;
            }

            boolean crafted = CitizenTools.craft(this.citizen, this.craftRecipe);
            if (!crafted) {
               this.citizen.setActivity("合成失败：材料不足");
            }

            this.craftRecipe = null;
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 10;
            break;
         case 14:
            if (this.targetBuilding == null || this.buildTarget == null) {
               this.state = CitizenGoal.State.IDLE;
               return;
            }

            ItemStack held = this.citizen.getMainHandItem();
            ResourceLocation needed = this.buildTarget.itemId() == null ? null : ResourceLocation.tryParse(this.buildTarget.itemId());
            BlockState occupied = level.getBlockState(this.buildTarget.pos());
            boolean wrongBlock = this.buildTarget.obstructedBy(occupied);
            if ((held.isEmpty() || needed == null || !BuiltInRegistries.ITEM.getKey(held.getItem()).equals(needed)) && !wrongBlock) {
               this.citizen.setActivity("手中建材丢失，回去重新领取");
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 20;
               return;
            }

            if (!CitizenBlocks.inReach(this.citizen, this.buildTarget.pos())) {
               if (!this.approachBlock(level, this.buildTarget.pos(), CitizenGoal.State.MOVING_BUILD_STEP)) {
                  this.giveUpStep(level, town, "几次都靠不近，先放下这一格");
               }

               return;
            }

            BlockState there = level.getBlockState(this.buildTarget.pos());
            if (this.buildTarget.obstructedBy(there)) {
               this.beginBreak(level, this.buildTarget.pos(), true);
               return;
            }

            this.placeBuildStep(level, town, held);
            break;
         case 15:
            if (this.pendingBuildItem == null || this.fetchSource == null) {
               this.abandonBuildFetch("取货任务已取消");
               return;
            }

            int fetchCount = ConstructionManager.fetchCount(this.targetBuilding, this.citizen.getUUID(), this.pendingBuildItem, level.getGameTime());
            if (fetchCount <= 0) {
               this.abandonBuildFetch("取货任务已失效，重新决策");
               return;
            }

            Container source = this.activeBuildFetchContainer(level, town);
            if (source == null) {
               this.abandonBuildFetch("原取货容器已失效，重新决策");
               return;
            }

            if (!CitizenBlocks.inReach(this.citizen, this.fetchSource.pos())) {
               this.abandonBuildFetch("没走到原取货容器，重新决策");
               return;
            }

            if (TownStorage.count(List.of(source), this.pendingBuildItem) <= 0) {
               this.abandonBuildFetch("原取货容器已空，重新决策");
               return;
            }

            if (!this.citizen.getMainHandItem().isEmpty()) {
               this.stowHeld(level, town);
               if (!this.citizen.getMainHandItem().isEmpty()) {
                  this.abandonBuildFetch("背包已满，取不了建材");
                  return;
               }
            }

            int want = Math.min(fetchCount, this.backpackRoomFor(this.pendingBuildItem));
            if (want <= 0) {
               this.abandonBuildFetch("背包装不下更多建材");
               return;
            }

            boolean fromSite = this.fetchSource.siteChest();
            ItemStack taken = TownStorage.fetchFrom(source, this.pendingBuildItem, want);
            if (taken.isEmpty()) {
               this.abandonBuildFetch("原取货容器已空，重新决策");
               return;
            }

            ItemStack hand = taken.copyWithCount(1);
            if (taken.getCount() > 1) {
               ItemStack surplus = taken.copyWithCount(taken.getCount() - 1);
               ItemStack leftover = this.citizen.addItem(surplus);
               if (!leftover.isEmpty()) {
                  hand.grow(leftover.getCount());
               }
            }

            this.citizen.setMainHandItem(hand);
            this.citizen.setActivity((fromSite ? "从工地箱取出 " : "从仓库箱取出 ") + this.shortName(this.pendingBuildItem) + " ×" + taken.getCount());
            this.pendingBuildItem = null;
            this.fetchSource = null;
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 0;
            break;
         case 16: {
            var slot = this.siteTransfer;
            this.siteTransfer = null;
            if (this.returningForSpace) {
               this.returningForSpace = false;
               this.state = State.IDLE;
               this.decisionCooldown = 10;
               BuildingInstance site = this.targetBuilding;
               String product = this.pendingBuildItem;
               this.pendingBuildItem = null;
               if (site != null && town.buildings.get(site.id) == site && site.hasSiteChest
                     && product != null && TownStorage.currentSiteSlot(level, site, slot) && CitizenBlocks.inReach(this.citizen, slot.pos())) {
                  this.makeInventoryRoom(level, site, product);
               }
               return;
            }
            if (this.targetBuilding == null || this.pendingBuildItem == null) {
               this.pendingBuildItem = null;
               this.pullCount = 0;
               this.state = CitizenGoal.State.IDLE;
               return;
            }

            if (!TownStorage.currentSiteSlot(level, this.targetBuilding, slot)
                  || !CitizenBlocks.inReach(this.citizen, slot.pos())
                  || TownStorage.count(List.of(slot.container()), this.pendingBuildItem) <= 0) {
               this.citizen.setActivity("没走到工地箱，稍后再试");
               this.pendingBuildItem = null;
               this.pullCount = 0;
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 20;
               return;
            }

            String item = this.pendingBuildItem;
            int pullWant = Math.max(1, this.pullCount);
            this.stowHeld(level, town);
            ItemStack pulled = TownStorage.extract(List.of(slot.container()), item, pullWant);
            if (!pulled.isEmpty()) {
               this.storeOrDrop(level, pulled);
               TownManager.markDirty(level);
               CitizenEntity var10000 = this.citizen;
               String var10001 = this.shortName(item);
               var10000.setActivity("从工地箱取出 " + var10001);
            }

            this.pendingBuildItem = null;
            this.pullCount = 0;
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 0;
            break;
         }
         case 17:
            if (this.escapeHole(level)) {
               return;
            }

            if (this.targetBlock == null || this.pendingBuildItem == null) {
               this.state = CitizenGoal.State.IDLE;
               return;
            }

            BlockState at = level.getBlockState(this.targetBlock);
            MaterialGatherer.Spec spec = MaterialGatherer.resolve(this.pendingBuildItem);
            if (spec == null || !MaterialGatherer.matchesGatherBlock(at, spec, this.pendingBuildItem)) {
               this.citizen.setActivity("目标资源已消失");
               this.targetBlock = null;
               this.pendingBuildItem = null;
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 15;
               return;
            }

            if (!CitizenBlocks.inReach(this.citizen, this.targetBlock)) {
               BlockPos leaf = CitizenBlocks.blockingLeaf(this.citizen, this.targetBlock);
               if (leaf != null) {
                  if (this.leafClears >= 12) {
                     this.banGather(this.targetBlock);
                     this.giveUpStep(level, town, "树叶太多够不着，先换个目标");
                     this.targetBlock = null;
                     return;
                  }

                  ++this.leafClears;
                  this.keptGather = this.targetBlock;
                  this.beginBreak(level, leaf, false);
                  this.citizen.setActivity("先清掉挡住的树叶");
                  return;
               }

               if (this.approachBlock(level, this.targetBlock, CitizenGoal.State.MOVING_GATHER)) {
                  return;
               }

               BlockPos hands = this.nearestInReach(level, town, this.pendingBuildItem);
               if (hands != null) {
                  this.targetBlock = hands;
                  this.approachFails = 0;
                  this.beginBreak(level, hands, false);
                  this.citizen.setActivity("采集 " + this.shortName(this.pendingBuildItem));
                  return;
               }

               if (this.approachFails <= 4) {
                  this.trySidestep(level);
                  this.citizen.setActivity("换个站位再采 " + this.shortName(this.pendingBuildItem));
                  return;
               }

               this.banGather(this.targetBlock);
               this.giveUpStep(level, town, this.shortName(this.pendingBuildItem) + " 暂时够不到，先做别的");
               this.targetBlock = null;
               return;
            }

            if (spec.tool() == MaterialGatherer.ToolNeed.PICKAXE && !(this.citizen.getMainHandItem().getItem() instanceof PickaxeItem) && !CitizenTools.equipFromInventory(this.citizen, CitizenTools.Kind.PICKAXE)) {
               this.citizen.setActivity("挖石头需要镐");
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 20;
               return;
            }

            this.beginBreak(level, this.targetBlock, false);
            break;
         case 18:
            if (this.targetBlock == null) {
               this.state = CitizenGoal.State.IDLE;
               return;
            }

            BlockState stateAtBlock = level.getBlockState(this.targetBlock);
            if (this.blockAction == CitizenGoal.BlockAction.MINE && (!TownManager.isMineableOre(stateAtBlock) || TownStructures.isProtectedMineBlock(stateAtBlock))) {
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 10;
               return;
            }

            if (this.blockAction == CitizenGoal.BlockAction.LUMBER && !TownManager.isLog(stateAtBlock)) {
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 10;
               return;
            }

            if (this.blockAction != CitizenGoal.BlockAction.PLACE_CHEST && this.blockAction != CitizenGoal.BlockAction.PLACE_TABLE && this.blockAction != CitizenGoal.BlockAction.PLACE_FURNACE) {
               this.reachAttempts = 0;
               if (!CitizenBlocks.inReach(this.citizen, this.targetBlock)) {
                  if (!this.approachBlock(level, this.targetBlock, CitizenGoal.State.MOVING_BLOCK)) {
                     this.giveUpStep(level, town, "几次都靠不近，先换一个目标");
                     this.targetBlock = null;
                  }

                  return;
               }

               this.beginBreak(level, this.targetBlock, false);
               break;
            }

            if (CitizenBlocks.inReach(this.citizen, this.targetBlock)) {
               this.placeCarriedBlock(level, town);
               return;
            }

            if (!this.approachBlock(level, this.targetBlock, CitizenGoal.State.MOVING_BLOCK)) {
               this.reachAttempts += 10;
            } else {
               ++this.reachAttempts;
            }

            if (this.reachAttempts > 10) {
               BlockPos near = this.findPlaceSpot(level, this.citizen.blockPosition().above());
               if (near != null && !near.equals(this.targetBlock)) {
                  this.targetBlock = near;
                  this.reachAttempts = 0;
                  this.approachFails = 0;
                  this.startTravelToBlock(level, near, this.blockAction, this.citizen.activity());
               } else {
                  this.giveUpStep(level, town, "几次都靠不近，先换一个目标");
                  this.targetBlock = null;
                  this.reachAttempts = 0;
               }
            }

            return;
         case 19: {
            if (this.targetBuilding == null) {
               this.targetBuilding = town.warehouse();
            }

            int depositTotal = this.depositInventory(level, town, this.targetBuilding);
            TownManager.addContribution(town, this.citizen, depositTotal);
            this.citizen.setActivity("存入 " + depositTotal + " 件产出");
            this.tripCount = 0;
            TownManager.markDirty(level);
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 20;
            break;
         }
         case 20: {
            int merchTaken = this.merchantPickupGoods(level, town);
            BuildingInstance market = town.market();
            if (market != null && this.startTravel(level, market.corePos(), CitizenGoal.State.MOVING_MERCHANT_DROP)) {
               this.citizen.setActivity("携带 " + merchTaken + " 件商品前往市场");
            } else {
               this.state = CitizenGoal.State.IDLE;
            }
            break;
         }
         case 21:
            int moved = this.depositInventory(level, town, town.market());
            TownManager.addContribution(town, this.citizen, moved);
            int money = this.merchantPickupMoney(level, town);
            BuildingInstance warehouse = town.warehouse();
            if (warehouse != null && this.startTravel(level, warehouse.corePos(), CitizenGoal.State.MOVING_MERCHANT_BANK)) {
               this.citizen.setActivity("带 " + money + " 个货币回仓库");
            } else {
               this.state = CitizenGoal.State.IDLE;
            }
            break;
         case 22: {
            int bankTotal = Banknotes.moveStacks(List.of(this.citizen.inventory()), TownStorage.warehouseContainers(level, town), 8);
            TownManager.addContribution(town, this.citizen, bankTotal);
            this.citizen.setActivity("货款已入库 " + bankTotal + " 元");
            TownManager.markDirty(level);
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 40;
            break;
         }
         case 23: {
            if (this.scanOutward(level, town)) {
               return;
            }
            String looking = this.scoutItem == null ? this.pendingBuildItem : this.scoutItem;
            BlockPos found = looking == null ? null
                  : this.findNearestGather(level, town, looking, this.targetBuilding);
            if (found != null) {
               if (town != null) {
                  town.rememberScout(found);
               }
               this.scoutTries = 0;
               this.startGather(level, town, looking, this.pendingBuildItem, this.targetBuilding);
               return;
            }
            if (!this.startScout(level, town, looking, this.pendingBuildItem, this.targetBuilding)) {
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 40;
            }
            break;
         }
         case 24:
            this.continueDig(level, town);
            break;
         case 25:
            if (this.pickupDropId != null) {
               this.failedDropId = this.pickupDropId;
               this.failedDropUntil = level.getGameTime() + 1200L;
            }

            this.pickupDropId = null;
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 5;
      }

   }

   private int merchantPickupGoods(ServerLevel level, Town town) {
      int total = 0;

      for(String item : MarketManager.goods()) {
         if (this.inventoryCount() >= 24) {
            break;
         }

         int stock = MarketManager.stock(level, town, item);
         int target = CivitasData.rules().marketTargetStock();
         int need = Math.min(target - stock, 4);
         if (need > 0) {
            ItemStack stack = TownStorage.extract(TownStorage.warehouseContainers(level, town), item, need);
            if (!stack.isEmpty()) {
               ItemStack leftover = this.citizen.addItem(stack);
               int moved = stack.getCount() - leftover.getCount();
               total += moved;
               if (!leftover.isEmpty()) {
                  TownStorage.insert(TownStorage.warehouseContainers(level, town), leftover);
               }
            }
         }
      }

      return total;
   }

   private int merchantPickupMoney(ServerLevel level, Town town) {
      return Banknotes.moveStacks(TownStorage.marketContainers(level, town), List.of(this.citizen.inventory()), 4);
   }

   private static int burn(int ticks) {
      return Math.max(0, ticks - 1);
   }

   private boolean keepOnPerson(ItemStack stack) {
      if (stack.isEmpty()) {
         return true;
      } else if (!(stack.getItem() instanceof AxeItem) && !(stack.getItem() instanceof PickaxeItem) && !(stack.getItem() instanceof HoeItem) && !(stack.getItem() instanceof ShovelItem)) {
         ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
         return id != null && CivitasData.rules().isFood(id.toString());
      } else {
         return true;
      }
   }

   private boolean takeSiteTool(ServerLevel level, Town town, CitizenTools.Kind kind) {
      for(BuildingInstance building : town.buildings.values()) {
         Container chest = TownStorage.siteContainer(level, building);
         if (chest != null) {
            for(int i = 0; i < chest.getContainerSize(); ++i) {
               ItemStack stack = chest.getItem(i);
               boolean var10000;
               switch (kind) {
                  case HOE -> var10000 = stack.getItem() instanceof HoeItem;
                  case PICKAXE -> var10000 = stack.getItem() instanceof PickaxeItem;
                  case AXE -> var10000 = stack.getItem() instanceof AxeItem;
                  default -> throw new MatchException((String)null, (Throwable)null);
               }

               boolean match = var10000;
               if (match) {
                  ItemStack taken = chest.removeItem(i, 1);
                  chest.setChanged();
                  if (!this.citizen.getMainHandItem().isEmpty()) {
                     ItemStack previousHand = this.citizen.getMainHandItem().copy();
                     this.citizen.setMainHandItem(ItemStack.EMPTY);
                     this.storeOrDrop(level, previousHand);
                  }

                  this.citizen.setMainHandItem(taken);
                  this.citizen.setActivity("从工地箱拿起工具");
                  return true;
               }
            }
         }
      }

      return false;
   }

   private static BlockPos siteChestPos(BuildingInstance site) {
      return new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
   }

   // A recipe can have all its ingredients but no slot for the output.
   // Recheck both containers on arrival, never reserve or remove a stack in transit.
   boolean makeInventoryRoom(ServerLevel level, BuildingInstance site, String product) {
      Container bag = this.citizen.inventory();
      if (site == null || !site.hasSiteChest) return false;
      for (int i = 0; i < bag.getContainerSize(); i++) {
         if (bag.getItem(i).isEmpty()) return false;
      }
      var chests = TownStorage.siteSlots(level, site);
      if (chests.isEmpty()) return false;
      var ingredients = MaterialGatherer.craftIngredients(product);
      for (int i = 0; i < bag.getContainerSize(); i++) {
         ItemStack stack = bag.getItem(i);
         if (CitizenEntity.isReserved(stack) || this.keepOnPerson(stack)) continue;
         String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
         if (id.equals(product) || ingredients.stream().anyMatch(ing -> id.equals(ing.itemId()))) continue;
         TownStorage.ContainerSlot dest = null;
         for (var chest : chests) {
            if (TownStorage.fitsStack(chest.container(), stack)) {
               dest = chest;
               break;
            }
         }
         if (dest == null) continue;
         BlockPos pos = dest.pos();
         if (!CitizenBlocks.inReach(this.citizen, pos)) {
            // A distant chest can be outside the navigation search radius.
            // repath() uses intermediate waypoints until the site is close enough.
            BlockPos stand = this.citizen.blockPosition().distSqr(pos) >= 256
                  ? pos : this.findReachStand(level, pos);
            if (stand == null) return false;
            this.siteTransfer = dest;
            this.returningForSpace = true;
            this.targetBuilding = site;
            this.pendingBuildItem = product;
            this.citizen.setActivity("去工地箱腾出背包空间");
            return this.beginMove(level, stand, State.MOVING_SITE_PULL);
         }
         int left = TownStorage.insertIntoInventory(dest.container(), stack);
         bag.removeItem(i, stack.getCount() - left);
         TownManager.markDirty(level);
         this.debugLast = "craft-room:" + id;
         this.citizen.setActivity("存放材料，腾出背包空间");
         this.decisionCooldown = 4;
         return true;
      }
      // Bag and every known site chest are full: place a temporary overflow chest beside them.
      if (this.placeOverflowChest(level, site, product)) {
         return true;
      }
      return false;
   }

   /** Place an extra chest next to the site chest when bag + chest are both full. */
   private boolean placeOverflowChest(ServerLevel level, BuildingInstance site, String product) {
      if (site == null || !site.hasSiteChest) {
         return false;
      }
      BlockPos primary = siteChestPos(site);
      if (primary == null) {
         return false;
      }
      // Only place when a chest is already in hand/bag. Do not start a supply walk from
      // makeInventoryRoom — callers treat "false" as "no room and no local fix".
      if (this.citizen.countItem("minecraft:chest") <= 0) {
         int crafted = MaterialGatherer.advanceInventorySteps(this.citizen, "minecraft:chest");
         if (crafted > 0) {
            this.citizen.setActivity("合成临时箱子");
            this.decisionCooldown = 8;
            this.debugLast = "overflow-craft";
            return true;
         }
         return false;
      }
      BlockPos spot = null;
      boolean hasSpace = false;
      for (Direction dir : Direction.Plane.HORIZONTAL) {
         BlockPos cand = primary.relative(dir);
         if (!level.hasChunkAt(cand) || !level.getBlockState(cand).canBeReplaced()
               || !level.getBlockState(cand.below()).isFaceSturdy(level, cand.below(), Direction.UP)) continue;
         hasSpace = true;
         if (CitizenBlocks.inReach(this.citizen, cand)) {
            spot = cand;
            break;
         }
      }
      if (spot == null) {
         if (!hasSpace || CitizenBlocks.inReach(this.citizen, primary)) return false;
         BlockPos stand = this.findReachStand(level, primary);
         if (stand == null) return false;
         var slots = TownStorage.siteSlots(level, site);
         if (slots.isEmpty()) return false;
         this.siteTransfer = slots.getFirst();
         this.returningForSpace = true;
         this.targetBuilding = site;
         this.pendingBuildItem = product;
         this.citizen.setActivity("去放临时箱子");
         return this.beginMove(level, stand, State.MOVING_SITE_PULL);
      }
      ItemStack shown = this.citizen.removeItem("minecraft:chest", 1);
      if (shown.isEmpty()) {
         return false;
      }

      Direction out = TownStructures.doorFacing(site.facing);
      BlockState placing = Blocks.CHEST.defaultBlockState()
            .setValue(ChestBlock.FACING, out.getOpposite())
            .setValue(ChestBlock.TYPE, ChestType.SINGLE);
      if (!CitizenBlocks.place(level, this.citizen, spot, placing)) {
         this.storeOrDrop(level, shown);
         return false;
      }
      TownStorage.markOverflow(level, site, spot);
      this.citizen.setActivity("放好了临时箱子");
      this.debugLast = "overflow-chest:" + spot.toShortString();
      TownManager.markDirty(level);
      this.decisionCooldown = 4;
      return true;
   }

   private boolean pullFromSiteChest(ServerLevel level, Town town, BuildingInstance site, String itemId, int count) {
      if (site == null || itemId == null || count <= 0) return false;
      for (var slot : TownStorage.siteSlots(level, site)) {
         if (TownStorage.count(List.of(slot.container()), itemId) <= 0) continue;
         if (CitizenBlocks.inReach(this.citizen, slot.pos())) {
            ItemStack pulled = TownStorage.extract(List.of(slot.container()), itemId, count);
            if (pulled.isEmpty()) continue;
            this.storeOrDrop(level, pulled);
            TownManager.markDirty(level);
            this.citizen.setActivity("从工地箱取出 " + this.shortName(itemId));
            return true;
         }
         BlockPos stand = this.findFetchStand(level, slot.pos());
         if (stand == null) continue;
         this.siteTransfer = slot;
         this.pendingBuildItem = itemId;
         this.returningForSpace = false;
         this.pullCount = count;
         this.targetBuilding = site;
         this.citizen.setActivity("去工地箱取 " + this.shortName(itemId));
         return this.beginMove(level, stand, State.MOVING_SITE_PULL);
      }
      return false;
   }

   private BuildingInstance findSiteWithItem(ServerLevel level, Town town, String itemId) {
      if (town != null && itemId != null) {
         for(BuildingInstance building : town.buildingList()) {
            if (building.hasSiteChest && TownStorage.countSite(level, building, itemId) > 0) {
               return building;
            }
         }

         return null;
      } else {
         return null;
      }
   }

   private boolean bootstrapSite(ServerLevel level, Town town) {
      BuildingInstance site = null;

      for(BuildingInstance building : town.buildingList()) {
         if (building.type() != null && building.status != BuildingStatus.COMPLETE && building.status != BuildingStatus.ACTIVE) {
            SitePlots.adoptChest(level, building);
            if (!building.hasSiteChest && this.reachableAnchor(level, SitePlots.chestAnchor(level, building)) != null) {
               site = building;
               break;
            }
         }
      }

      if (site == null) {
         return false;
      } else {
         this.targetBuilding = site;
         if (this.citizen.countItem("minecraft:chest") > 0) {
            BlockPos anchor = this.reachableAnchor(level, SitePlots.chestAnchor(level, site));
            if (anchor == null) {
               this.citizen.setActivity("工地入口够不着");
               this.decisionCooldown = 60;
               return false;
            } else {
               this.targetBlock = anchor;
               this.blockAction = CitizenGoal.BlockAction.PLACE_CHEST;
               return this.startTravelToBlock(level, anchor, CitizenGoal.BlockAction.PLACE_CHEST, "去工地入口放置箱子");
            }
         } else {
            String planks = SitePlots.preferredPlanks(town);
            if (this.citizen.countItem(planks) < 4) {
               for(String alt : List.of("minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks")) {
                  if (this.citizen.countItem(alt) >= 4) {
                     planks = alt;
                     break;
                  }
               }
            }

            long now = level.getGameTime();
            BlockPos sharedTable = SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 16, this::avoidedStation);

            int myTables = SiteBoard.held(this.citizen, "minecraft:crafting_table");
            if (sharedTable != null && myTables > 0) {
               this.stowHeld(level, town);
               this.citizen.setActivity("工地已有工作台，多余的留在背包");
               this.decisionCooldown = 20;
            } else {
               if (sharedTable == null && myTables > 0) {
                  if (!SiteBoard.claim(site, "place_table", this.citizen.getUUID(), now, 200L)) {
                     this.citizen.setActivity("等别人放下唯一的工作台");
                     this.decisionCooldown = 20;
                     return true;
                  }

                  BlockPos anchor = this.reachableAnchor(level, SitePlots.stationAnchor(level, site));
                  if (anchor == null) {
                     this.citizen.setActivity("工地工作台位够不着");
                     this.decisionCooldown = 60;
                     return true;
                  }

                  if (CitizenBlocks.inReach(this.citizen, anchor)) {
                     this.targetBlock = anchor;
                     this.targetBuilding = site;
                     this.blockAction = CitizenGoal.BlockAction.PLACE_TABLE;
                     this.placeCarriedBlock(level, town);
                     return true;
                  }

                  this.targetBlock = anchor;
                  this.blockAction = CitizenGoal.BlockAction.PLACE_TABLE;
                  return this.startTravelToBlock(level, anchor, CitizenGoal.BlockAction.PLACE_TABLE, "去放下唯一的工作台");
               }

               if (sharedTable == null && this.citizen.countItem(planks) >= 4 && SiteBoard.tablesInHands(town, level) == 0) {
                  if (!SiteBoard.claim(site, "make_table", this.citizen.getUUID(), now, 80L)) {
                     this.citizen.setActivity("等别人做好工作台");
                     this.decisionCooldown = 20;
                     return true;
                  }

                  this.citizen.swing(InteractionHand.MAIN_HAND);
                  if (MaterialGatherer.tryFieldCraft(this.citizen, "minecraft:crafting_table")) {
                     this.citizen.setActivity("合成工作台");
                     this.decisionCooldown = 15;
                     return true;
                  }
               }
            }

            boolean nearTable = sharedTable != null && (this.citizen.distanceToSqr(Vec3.atCenterOf(sharedTable)) < (double)36.0F || MaterialGatherer.nearBlock(this.citizen, Blocks.CRAFTING_TABLE, 6));
            if (this.citizen.countItem(planks) >= 8 && sharedTable != null) {
               if (!SitePlots.claimStation(site, this.citizen.getUUID(), now)) {
                  this.citizen.setActivity("等别人用完工作台");
                  this.decisionCooldown = 20;
                  return true;
               }

               if (!nearTable) {
                  this.pendingBuildItem = "minecraft:chest";
                  this.craftingTable = sharedTable;
                  this.craftRecipe = null;
                  return this.startTravel(level, sharedTable, CitizenGoal.State.MOVING_CRAFT);
               }

               if (MaterialGatherer.tryFieldCraft(this.citizen, "minecraft:chest")) {
                  this.citizen.setActivity("合成工地箱");
                  this.decisionCooldown = 10;
                  return true;
               }
            }

            boolean needPlanks = this.citizen.countItem(planks) < 8 && this.citizen.countItem("minecraft:oak_planks") < 8;
            boolean hasLog = this.citizen.countItem(SitePlots.preferredLog(town)) > 0 || this.citizen.countItem("minecraft:oak_log") > 0;
            if (needPlanks && hasLog) {
               if (!SiteBoard.claim(site, "saw", this.citizen.getUUID(), now, 40L)) {
                  this.citizen.setActivity("等别人锯完这批木板");
                  this.decisionCooldown = 15;
                  return true;
               } else {
                  this.citizen.swing(InteractionHand.MAIN_HAND);
                  if (MaterialGatherer.tryFieldCraft(this.citizen, planks)) {
                     this.citizen.setActivity("把原木锯成木板");
                     this.decisionCooldown = 20;
                     return true;
                  } else {
                     this.citizen.setActivity("没有原木可锯");
                     this.decisionCooldown = 40;
                     return true;
                  }
               }
            } else {
               String log = SitePlots.preferredLog(town);
               if (this.startGather(level, town, log, log, site)) {
                  CitizenEntity var10000 = this.citizen;
                  String var10001 = this.shortName(log);
                  var10000.setActivity("空手去砍" + var10001);
                  return true;
               } else {
                  return !log.equals("minecraft:oak_log") && this.startGather(level, town, "minecraft:oak_log", "minecraft:oak_log", site) ? true : this.startScout(level, town, log, log, site);
               }
            }
         }
      }
   }

   private boolean ensureStation(ServerLevel level, Town town, BuildingInstance site, String itemId, String product) {
      if (site != null && "minecraft:crafting_table".equals(itemId)) {
         BlockPos existing = SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 12, this::avoidedStation);
         if (existing != null) {
            this.pendingBuildItem = product;
            this.craftingTable = existing;
            this.craftRecipe = null;
            return this.startTravel(level, existing, CitizenGoal.State.MOVING_CRAFT);
         }
      }

      if (site != null && "minecraft:furnace".equals(itemId)) {
         int have = SitePlots.countWorkBlocks(level, site, Blocks.FURNACE, 12);
         boolean backlog = this.citizen.countItem("minecraft:raw_iron") > 0 || this.citizen.countItem("minecraft:raw_gold") > 0 || this.citizen.countItem("minecraft:sand") > 0;
         if (have >= 2 || have >= 1 && !backlog) {
            BlockPos existing = SitePlots.findWorkBlock(level, site, Blocks.FURNACE, 12, this::avoidedStation);
            if (existing != null) {
               this.craftRecipe = null;
               this.pendingBuildItem = product;
               return this.startTravel(level, existing, CitizenGoal.State.MOVING_CRAFT);
            }
         }
      }

      if (this.citizen.countItem(itemId) > 0 && site != null) {
         BlockPos anchor = "minecraft:furnace".equals(itemId) ? SitePlots.stationAnchor(level, site).relative(Direction.WEST) : SitePlots.stationAnchor(level, site);
         anchor = this.reachableAnchor(level, anchor);
         if (anchor == null) {
            return false;
         }
         BlockAction action = "minecraft:furnace".equals(itemId) ? CitizenGoal.BlockAction.PLACE_FURNACE : CitizenGoal.BlockAction.PLACE_TABLE;
         this.targetBuilding = site;
         String var10004 = this.shortName(itemId);
         return this.startTravelToBlock(level, anchor, action, "放置" + var10004);
      } else if (site != null && this.citizen.countItem(itemId) <= 0 && this.pullFromSiteChest(level, town, site, itemId, 1)) {
         return true;
      } else if (MaterialGatherer.tryFieldCraft(this.citizen, itemId)) {
         CitizenEntity var10000 = this.citizen;
         String var10001 = this.shortName(itemId);
         var10000.setActivity("合成" + var10001);
         this.decisionCooldown = 10;
         return true;
      } else {
         return false;
      }
   }

   private boolean deliverCarried(ServerLevel level, Town town) {
      SupplyRequest req = this.findSupplyRequest(town, this.supplyRequestId);
      BuildingInstance site = req != null && req.siteId != null ? (BuildingInstance)town.buildings.get(req.siteId) : null;
      if (site == null || !site.hasSiteChest) {
         site = null;

         for(BuildingInstance building : town.buildingList()) {
            if (building.hasSiteChest && building.status != BuildingStatus.COMPLETE && building.status != BuildingStatus.ACTIVE) {
               site = building;
               break;
            }
         }
      }

      if (site != null && site.hasSiteChest) {
         this.deliverToSite = true;
         this.supplyDeliverToWorkplace = false;
         this.targetBuilding = site;
         if (this.startTravel(level, siteChestPos(site), CitizenGoal.State.MOVING_HAUL_DROP)) {
            this.citizen.setActivity("把材料送到工地箱");
            return true;
         }
      }

      BuildingInstance warehouse = town.warehouse();
      if (warehouse != null && this.startTravel(level, warehouse.corePos(), CitizenGoal.State.MOVING_HAUL_DROP)) {
         this.deliverToSite = false;
         this.citizen.setActivity("搬运入库：" + this.citizen.carriedSummary());
         return true;
      } else {
         return false;
      }
   }

   private void finishGather(ServerLevel level, Town town) {
      if (this.targetBlock == null) {
         this.state = CitizenGoal.State.IDLE;
      } else {
         BlockState at = level.getBlockState(this.targetBlock);
         if (at.isAir()) {
            this.state = CitizenGoal.State.IDLE;
            this.targetBlock = null;
         } else {
            List<ItemStack> drops = Block.getDrops(at, level, this.targetBlock, level.getBlockEntity(this.targetBlock), this.citizen, this.citizen.getMainHandItem());
            level.destroyBlock(this.targetBlock, false);
            if (!this.citizen.getMainHandItem().isEmpty()) {
               CitizenTools.damageTool(this.citizen, 1);
            }

            int stored = 0;

            for(ItemStack drop : drops) {
               if (!drop.isEmpty()) {
                  ItemStack converted = MaterialGatherer.convertTowardNeed(this.pendingBuildItem == null ? "" : this.pendingBuildItem, drop);
                  ItemStack leftover = this.citizen.addItem(converted);
                  stored += converted.getCount() - (leftover.isEmpty() ? 0 : leftover.getCount());
                  if (!leftover.isEmpty()) {
                     Block.popResource(level, this.targetBlock, leftover);
                  }
               }
            }

            if (this.pendingBuildItem != null) {
               MaterialGatherer.advanceInventory(this.citizen, this.pendingBuildItem);
            }

            BuildingInstance dest = this.targetBuilding;
            if ((dest == null || !dest.hasSiteChest) && town != null) {
               for(BuildingInstance building : town.buildingList()) {
                  if (building.hasSiteChest && building.status != BuildingStatus.COMPLETE) {
                     dest = building;
                     break;
                  }
               }
            }

            if (this.inventoryCount() >= 8) {
               this.depositInventory(level, town, dest);
            }

            TownManager.addContribution(town, this.citizen, Math.max(1, stored));
            this.citizen.setActivity("采到材料");
            this.targetBlock = null;
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 8;
            TownManager.markDirty(level);
         }
      }
   }

   private BlockPos reachableAnchor(ServerLevel level, BlockPos anchor) {
      if (anchor == null) {
         return null;
      } else {
         return this.findReachStand(level, anchor) != null ? anchor : this.findPlaceSpot(level, anchor);
      }
   }

   private BlockPos findPlaceSpot(ServerLevel level, BlockPos center) {
      for(int dy = 0; dy <= 2; ++dy) {
         for(int dx = -3; dx <= 3; ++dx) {
            for(int dz = -3; dz <= 3; ++dz) {
               BlockPos pos = center.offset(dx, dy, dz);
               BlockState there = level.getBlockState(pos);
               if (there.isAir() || there.canBeReplaced()) {
                  BlockPos below = pos.below();
                  if (!level.getBlockState(below).isAir() && level.getBlockState(below).isFaceSturdy(level, below, Direction.UP) && this.findReachStand(level, pos) != null) {
                     return pos;
                  }
               }
            }
         }
      }

      return null;
   }

   private void placeCarriedBlock(ServerLevel level, Town town) {
      if (this.targetBlock != null && this.targetBuilding != null) {
         String var10000;
         switch (this.blockAction.ordinal()) {
            case 2 -> var10000 = "minecraft:chest";
            case 4 -> var10000 = "minecraft:furnace";
            default -> var10000 = "minecraft:crafting_table";
         }

         String itemId = var10000;
         BlockPos pos = this.targetBlock;
         BlockState there = level.getBlockState(pos);
         if (this.blockAction == CitizenGoal.BlockAction.PLACE_CHEST && there.is(Blocks.CHEST)) {
            boolean overflow = this.targetBuilding.hasSiteChest;
            if (!overflow) {
               SitePlots.rememberChest(this.targetBuilding, pos);
            }
            this.citizen.setActivity(overflow ? "临时箱子已就位" : "工地箱已就位");
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 10;
            TownManager.markDirty(level);
         } else {
            if (!there.isAir() && !there.canBeReplaced()) {
               pos = pos.relative(Direction.NORTH);
               there = level.getBlockState(pos);
            }

            BlockPos belowCheck = pos.below();
            boolean standableSpot = (there.isAir() || there.canBeReplaced()) && !level.getBlockState(belowCheck).isAir() && level.getBlockState(belowCheck).isFaceSturdy(level, belowCheck, Direction.UP);
            if (!standableSpot) {
               BlockPos alt = this.findPlaceSpot(level, this.targetBlock);
               if (alt != null) {
                  this.targetBlock = alt;
                  pos = alt;
                  there = level.getBlockState(alt);
                  belowCheck = alt.below();
                  standableSpot = true;
               }
            }

            if (!standableSpot) {
               this.citizen.setActivity("放置点被挡住，换个位置");
               this.state = CitizenGoal.State.IDLE;
               this.decisionCooldown = 20;
            } else if (!CitizenBlocks.inReach(this.citizen, pos)) {
               this.targetBlock = pos;
               if (!this.approachBlock(level, pos, CitizenGoal.State.MOVING_BLOCK)) {
                  this.giveUpStep(level, town, "放不下去，先放下这个工作台");
               }

            } else {
               BlockPos below = pos.below();
               if (!level.getBlockState(below).isAir() && level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) {
                  if (!there.isAir() && !there.canBeReplaced()) {
                     this.citizen.setActivity("放置点被挡住");
                     this.state = CitizenGoal.State.IDLE;
                     this.decisionCooldown = 20;
                  } else if (this.citizen.countItem(itemId) <= 0) {
                     this.state = CitizenGoal.State.IDLE;
                     this.decisionCooldown = 10;
                  } else {
                     ItemStack shown = this.citizen.removeItem(itemId, 1);
                     BlockState placing;
                     if (this.blockAction == CitizenGoal.BlockAction.PLACE_CHEST) {
                        Direction out = TownStructures.doorFacing(this.targetBuilding.facing);
                        placing = (BlockState)((BlockState)Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, out.getOpposite())).setValue(ChestBlock.TYPE, ChestType.SINGLE);
                     } else if (this.blockAction == CitizenGoal.BlockAction.PLACE_FURNACE) {
                        placing = (BlockState)Blocks.FURNACE.defaultBlockState().setValue(FurnaceBlock.FACING, Direction.NORTH);
                     } else {
                        placing = Blocks.CRAFTING_TABLE.defaultBlockState();
                     }

                     if (!CitizenBlocks.place(level, this.citizen, pos, placing)) {
                        this.storeOrDrop(level, shown);
                        this.citizen.setActivity("放不下去");
                        this.state = CitizenGoal.State.IDLE;
                        this.decisionCooldown = 15;
                     } else {
                        if (this.blockAction == CitizenGoal.BlockAction.PLACE_CHEST) {
                           if (!this.targetBuilding.hasSiteChest) {
                              SitePlots.rememberChest(this.targetBuilding, pos);
                              this.citizen.setActivity("放好了工地箱");
                           } else {
                              this.citizen.setActivity("放好了临时箱子");
                           }
                        } else if (this.blockAction == CitizenGoal.BlockAction.PLACE_FURNACE) {
                           this.citizen.setActivity("放好了熔炉");
                        } else {
                           this.citizen.setActivity("放好了工作台");
                        }

                        TownManager.markDirty(level);
                        this.state = CitizenGoal.State.IDLE;
                        this.decisionCooldown = 10;
                     }
                  }
               } else {
                  this.citizen.setActivity("放置点不稳，换个位置");
                  this.state = CitizenGoal.State.IDLE;
                  this.decisionCooldown = 20;
               }
            }
         }
      } else {
         this.state = CitizenGoal.State.IDLE;
      }
   }

   private BlockPos nearbyRoad(ServerLevel level, int x, int z) {
      BlockPos best = null;

      for(int dx = -3; dx <= 3; ++dx) {
         for(int dz = -3; dz <= 3; ++dz) {
            int ground = TownStructures.surfaceBlockY(level, x + dx, z + dz);
            BlockState state = level.getBlockState(new BlockPos(x + dx, ground, z + dz));
            if (state.is(Blocks.DIRT_PATH) || state.is(Blocks.GRAVEL) || state.is(Blocks.STONE_BRICKS) || state.is(Blocks.COBBLESTONE)) {
               best = new BlockPos(x + dx, ground, z + dz);
               if (state.is(Blocks.DIRT_PATH) || state.is(Blocks.GRAVEL)) {
                  return best;
               }
            }
         }
      }

      return best;
   }

   private int depositInventory(ServerLevel level, Town town, BuildingInstance building) {
      List<Container> first = new ArrayList();
      if (building != null) {
         Container chest = TownStorage.siteContainer(level, building);
         if (chest != null) {
            first.add(chest);
         }

         first.addAll(TownStorage.containersFor(level, building));
      }

      List<Container> warehouse = TownStorage.warehouseContainers(level, town);
      int total = 0;

      for(int i = 0; i < this.citizen.inventory().getContainerSize(); ++i) {
         ItemStack stack = this.citizen.inventory().getItem(i);
         if (!stack.isEmpty() && !this.keepOnPerson(stack)) {
            ItemStack taken = this.citizen.inventory().removeItem(i, stack.getCount());
            int leftover = TownStorage.insert(first, taken);
            if (leftover > 0) {
               leftover = TownStorage.insert(warehouse, taken.copyWithCount(leftover));
            }

            if (leftover > 0) {
               this.citizen.inventory().setItem(i, taken.copyWithCount(leftover));
            }

            total += taken.getCount() - leftover;
         }
      }

      return total;
   }

   private void releaseHeld(ServerLevel level, Town town) {
      this.stowHeld(level, town);
   }

   private List<Container> reachableSiteChests(ServerLevel level, BuildingInstance site) {
      return TownStorage.siteSlots(level, site).stream()
            .filter(slot -> CitizenBlocks.inReach(this.citizen, slot.pos()))
            .map(TownStorage.ContainerSlot::container).toList();
   }

   private void stowHeld(ServerLevel level, Town town) {
      ItemStack held = this.citizen.getMainHandItem();
      if (!held.isEmpty()) {
         this.citizen.setMainHandItem(ItemStack.EMPTY);
         if (this.targetBuilding != null && this.targetBuilding.hasSiteChest && !CitizenEntity.isReserved(held)) {
            var chests = this.reachableSiteChests(level, this.targetBuilding);
            if (!chests.isEmpty()) {
               int left = TownStorage.insert(chests, held);
               if (left <= 0) {
                  return;
               }

               held = held.copyWithCount(left);
            }
         }

         ItemStack rest = this.citizen.addItem(held);
         if (!rest.isEmpty()) {
            this.citizen.setMainHandItem(rest);
         }

      }
   }

   private void giveUpStep(ServerLevel level, Town town, String why) {
      if (this.digBlocks != null) {
         debugDig = "abort:" + this.digIndex + "/" + this.digBlocks.size() + ":" + why + ":at=" + this.citizen.blockPosition().toShortString();
      }

      if (this.digTarget != null) {
         this.banGather(this.digTarget);
         this.digTarget = null;
      }

      if (this.state == CitizenGoal.State.MOVING_BUILD_STEP && this.target != null) {
         this.standBan.put(this.target.asLong(), level.getGameTime() + 1200L);
      }

      if (this.targetBuilding != null && this.citizen != null && (this.targetBuilding.status == BuildingStatus.CONSTRUCTION || this.targetBuilding.status == BuildingStatus.UPGRADING) && this.openPathToSite(level, this.targetBuilding)) {
         this.citizen.setActivity("通道被堵，先挖开挡路的方块");
      } else {
         this.stowHeld(level, town);
         if (this.targetBuilding != null && this.citizen != null) {
            this.targetBuilding.taskOwner.entrySet().removeIf((entry) -> this.citizen.getUUID().equals(entry.getValue()));
         }

         if (this.targetBlock != null) {
            this.banGather(this.targetBlock);
         }

         if (this.targetBuilding != null && this.buildTarget != null && this.citizen != null) {
            ConstructionManager.noteUnreachable(this.targetBuilding, this.buildTarget.pos(), this.citizen.getUUID(), level.getGameTime());
         }

         this.approachFails = 0;
         this.leafClears = 0;
         this.breakForPlace = false;
         this.clearingBlock = false;
         this.digBlocks = null;
         this.digStands = null;
         this.digIndex = 0;
         this.buildTarget = null;
         this.targetBlock = null;
         this.keptGather = null;
         this.state = CitizenGoal.State.IDLE;
         this.decisionCooldown = 5;
         this.citizen.setActivity(why);
      }
   }

   private void work(ServerLevel level, Town town) {
      if (this.targetBuilding == null) {
         this.state = CitizenGoal.State.IDLE;
      } else {
         JobType job = CivitasData.jobOrNull(this.citizen.jobId());
         if (job == null) {
            this.state = CitizenGoal.State.IDLE;
         } else if (this.isNight(level.getDayTime()) && this.citizen.energy() < 35) {
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 20;
         } else if (this.citizen.hunger() < 25) {
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 20;
         } else {
            switch (job.action()) {
               case FARM:
                  this.farmWork(level, town, job);
                  break;
               default:
                  this.state = CitizenGoal.State.IDLE;
                  this.decisionCooldown = 20;
            }

         }
      }
   }

   private void farmWork(ServerLevel level, Town town, JobType job) {
      if (this.workCooldown > 0) {
         this.workCooldown = burn(this.workCooldown);
      } else {
         BuildingType type = this.targetBuilding.type();
         if (this.targetBuilding.status == BuildingStatus.COMPLETE && type != null) {
            if (!CitizenTools.holdingTool(this.citizen, CitizenTools.Kind.HOE)) {
               this.state = CitizenGoal.State.IDLE;
            } else {
               int produced = 0;
               List<Container> containers = TownStorage.containersFor(level, this.targetBuilding);

               for(Map.Entry entry : job.produce().entrySet()) {
                  ResourceLocation id = ResourceLocation.tryParse((String)entry.getKey());
                  Item item = id == null ? null : (Item)BuiltInRegistries.ITEM.get(id);
                  if (item != null) {
                     ItemStack stack = new ItemStack(item, (Integer)entry.getValue());
                     int leftover = TownStorage.insert(containers, stack);
                     produced += (Integer)entry.getValue() - leftover;
                     if (leftover > 0) {
                        ItemStack carried = this.citizen.addItem(stack.copyWithCount(leftover));
                        if (!carried.isEmpty()) {
                           Block.popResource(level, this.citizen.blockPosition(), carried);
                        }
                     }
                  }
               }

               if (produced == 0) {
                  ItemStack wheat = new ItemStack(Items.WHEAT, 1);
                  int leftover = TownStorage.insert(containers, wheat);
                  produced = 1 - leftover;
               }

               CitizenTools.damageTool(this.citizen, 1);
               TownManager.addContribution(town, this.citizen, produced);
               this.citizen.adjustSatisfaction(1);
               this.workCooldown = job.workInterval();
               this.citizen.setActivity("在农田耕作，收获 " + produced + " 份进木桶");
               TownManager.markDirty(level);
            }
         } else {
            this.state = CitizenGoal.State.IDLE;
         }
      }
   }

   private void sleeping(ServerLevel level, Town town) {
      if (!this.isNight(level.getDayTime()) && this.citizen.energy() > 35) {
         if (this.citizen.isSleeping()) {
            this.citizen.stopSleeping();
         }

         this.sleepBed = null;
         this.state = CitizenGoal.State.IDLE;
         this.decisionCooldown = 20;
         this.citizen.setActivity("起床");
      } else {
         if (this.sleepBed != null && !this.citizen.isSleeping() && level.getBlockState(this.sleepBed).getBlock() instanceof BedBlock && level.getBlockState(this.sleepBed).getValue(BedBlock.PART) == BedPart.FOOT) {
            try {
               this.citizen.startSleeping(this.sleepBed);
            } catch (Exception var4) {
            }
         }

         if (this.secondPulse) {
            this.citizen.setEnergy(this.citizen.energy() + 4);
            this.citizen.adjustSatisfaction(this.citizen.isSleeping() ? 2 : 1);
         }

         if (this.citizen.energy() >= 100 && this.isNight(level.getDayTime())) {
            this.citizen.setActivity(this.citizen.isSleeping() ? "睡在床上" : "睡觉中");
         }

      }
   }

   private boolean nearPlayer(ServerLevel level) {
      return !level.getEntitiesOfClass(ServerPlayer.class, this.citizen.getBoundingBox().inflate((double)4.0F), (player) -> !player.isSpectator()).isEmpty();
   }

   private boolean nearScarecrow(ServerLevel level) {
      BlockPos feet = this.citizen.blockPosition();

      for(int dx = -3; dx <= 3; ++dx) {
         for(int dy = 0; dy <= 3; ++dy) {
            for(int dz = -3; dz <= 3; ++dz) {
               if (level.getBlockState(feet.offset(dx, dy, dz)).is(Blocks.CARVED_PUMPKIN)) {
                  return true;
               }
            }
         }
      }

      return false;
   }

   private boolean nearMarket(ServerLevel level, Town town) {
      BuildingInstance market = null;

      for(BuildingInstance building : town.buildings.values()) {
         if (building.status == BuildingStatus.COMPLETE) {
            BuildingType type = building.type();
            if (type != null && type.id().getPath().equals("market")) {
               market = building;
               break;
            }
         }
      }

      return market == null ? false : this.citizen.blockPosition().closerThan(market.corePos(), (double)6.0F);
   }

   private boolean nearLectern(ServerLevel level) {
      BlockPos feet = this.citizen.blockPosition();

      for(int dx = -2; dx <= 2; ++dx) {
         for(int dy = 0; dy <= 1; ++dy) {
            for(int dz = -2; dz <= 2; ++dz) {
               if (level.getBlockState(feet.offset(dx, dy, dz)).getBlock() instanceof LecternBlock
                  || level.getBlockState(feet.offset(dx, dy, dz)).getBlock() instanceof com.civitas.block.StationBlock) {
                  return true;
               }
            }
         }
      }

      return false;
   }

   private boolean restOnNearbyBench(ServerLevel level) {
      BlockPos feet = this.citizen.blockPosition();

      for(int dx = -1; dx <= 1; ++dx) {
         for(int dz = -1; dz <= 1; ++dz) {
            BlockPos pos = feet.offset(dx, 0, dz);
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof StairBlock && (state.is(Blocks.OAK_STAIRS) || state.is(Blocks.SPRUCE_STAIRS) || state.is(Blocks.BIRCH_STAIRS))) {
               this.citizen.getNavigation().stop();
               return true;
            }
         }
      }

      return false;
   }

   private boolean preferLit(ServerLevel level, BlockPos stand) {
      for(int dx = -2; dx <= 2; ++dx) {
         for(int dy = 0; dy <= 2; ++dy) {
            for(int dz = -2; dz <= 2; ++dz) {
               if (level.getBlockState(stand.offset(dx, dy, dz)).is(Blocks.LANTERN)) {
                  return true;
               }
            }
         }
      }

      return false;
   }

   private boolean preferStreet(ServerLevel level, BlockPos stand) {
      BlockState below = level.getBlockState(stand.below());
      return below.is(Blocks.DIRT_PATH) || below.is(Blocks.STONE_BRICKS) || below.is(Blocks.STONE_BRICK_SLAB) || below.is(Blocks.COBBLESTONE);
   }

   private boolean startWander(ServerLevel level, Town town) {
      if (this.random.nextInt(5) == 0) {
         BuildingInstance hall = town.townHall();
         if (hall != null && hall.status == BuildingStatus.COMPLETE) {
            BlockPos lectern = TownStructures.findLectern(level, hall);
            BlockPos stand = lectern != null ? this.findStandNear(level, lectern) : this.findStandNear(level, hall.corePos());
            if (stand != null && this.startTravel(level, stand, CitizenGoal.State.MOVING_WANDER)) {
               this.citizen.setActivity(lectern != null ? "去大厅看告示" : "去大厅转转");
               return true;
            }
         }
      }

      for(int attempt = 0; attempt < 10; ++attempt) {
         int radius;
         double angle;
         if (attempt < 3 && this.random.nextBoolean()) {
            radius = 1 + this.random.nextInt(4);
            angle = this.random.nextDouble() * Math.PI * (double)2.0F;
         } else {
            radius = 4 + this.random.nextInt(16);
            angle = this.random.nextDouble() * Math.PI * (double)2.0F;
         }

         int x = town.center.getX() + (int)Math.round(Math.cos(angle) * (double)radius);
         int z = town.center.getZ() + (int)Math.round(Math.sin(angle) * (double)radius);
         if (level.hasChunkAt(new BlockPos(x, town.center.getY(), z))) {
            int y = TownStructures.surfaceY(level, x, z);
            BlockPos stand = this.findStandNear(level, new BlockPos(x, y, z));
            if (stand != null && (attempt >= 6 || this.preferStreet(level, stand) || !this.random.nextBoolean()) && (!level.isNight() || attempt >= 5 || this.preferLit(level, stand) || !this.random.nextBoolean())) {
               this.beginMove(level, stand, CitizenGoal.State.MOVING_WANDER);
               this.citizen.setActivity(level.isNight() && this.preferLit(level, stand) ? "沿灯散步" : (this.preferStreet(level, stand) ? "沿街散步" : "在城镇内散步"));
               return true;
            }
         }
      }

      return false;
   }

   private BlockPos findStandNear(ServerLevel level, BlockPos center) {
      return this.findStand(level, center, 1, -2, false);
   }

   private BlockPos findStandNearBlock(ServerLevel level, BlockPos block) {
      return this.findStand(level, block, 3, -3, true);
   }

   private BlockPos findStand(ServerLevel level, BlockPos center, int maxDy, int minDy, boolean avoidExact) {
      if (!avoidExact) {
         for(int dy = maxDy; dy >= minDy; --dy) {
            BlockPos pos = center.offset(0, dy, 0);
            if (this.canStand(level, pos) && !this.occupiedByOther(level, pos)) {
               return pos;
            }
         }
      }

      List<BlockPos> columns = new ArrayList();

      for(int radius = 1; radius <= 4; ++radius) {
         for(int dx = -radius; dx <= radius; ++dx) {
            for(int dz = -radius; dz <= radius; ++dz) {
               if (Math.abs(dx) == radius || Math.abs(dz) == radius) {
                  columns.add(new BlockPos(dx, 0, dz));
               }
            }
         }
      }

      if (columns.isEmpty()) {
         return null;
      } else {
         int bias = Math.floorMod(this.citizen.getUUID().hashCode(), columns.size());
         BlockPos fallback = null;

         for(int i = 0; i < columns.size(); ++i) {
            BlockPos delta = (BlockPos)columns.get((i + bias) % columns.size());

            for(int dy = maxDy; dy >= minDy; --dy) {
               BlockPos pos = center.offset(delta.getX(), dy, delta.getZ());
               if ((!avoidExact || !pos.equals(center) && !pos.equals(center.above())) && this.canStand(level, pos)) {
                  if (fallback == null) {
                     fallback = pos;
                  }

                  if (!this.occupiedByOther(level, pos)) {
                     return pos;
                  }
               }
            }
         }

         return fallback;
      }
   }

   private boolean canStand(ServerLevel level, BlockPos pos) {
      if (!level.isLoaded(pos)) {
         return false;
      }
      BlockState feet = level.getBlockState(pos);
      BlockState head = level.getBlockState(pos.above());
      BlockState below = level.getBlockState(pos.below());
      // Climb aids are valid footing even though they are not full cubes.
      if (feet.is(Blocks.LADDER) || feet.is(Blocks.SCAFFOLDING)
            || below.is(Blocks.LADDER) || below.is(Blocks.SCAFFOLDING)) {
         return bodyPassable(feet) && bodyPassable(head);
      }
      return bodyPassable(feet) && bodyPassable(head) && walkableFloor(below);
   }

   private static boolean bodyPassable(BlockState state) {
      if (state.isAir()) {
         return true;
      } else if (!state.getFluidState().isEmpty()) {
         return false;
      } else {
         Block block = state.getBlock();
         if (!(block instanceof DoorBlock) && !(block instanceof FenceGateBlock) && !(block instanceof LadderBlock)) {
            if (block != Blocks.SHORT_GRASS && block != Blocks.TALL_GRASS && block != Blocks.FERN && block != Blocks.LARGE_FERN && block != Blocks.SNOW && block != Blocks.VINE && block != Blocks.TORCH && block != Blocks.WALL_TORCH && block != Blocks.REDSTONE_TORCH) {
               if (!state.is(BlockTags.FLOWERS) && !state.is(BlockTags.SAPLINGS) && !state.is(BlockTags.WOOL_CARPETS)) {
                  return !state.blocksMotion();
               } else {
                  return true;
               }
            } else {
               return true;
            }
         } else {
            return true;
         }
      }
   }

   private static boolean walkableFloor(BlockState state) {
      if (!state.isAir() && state.getFluidState().isEmpty()) {
         if (!state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS) && !state.is(Blocks.CACTUS) && !state.is(Blocks.MAGMA_BLOCK)) {
            Block block = state.getBlock();
            if (!(block instanceof FenceBlock) && !(block instanceof WallBlock)) {
               return state.isSolid() || block instanceof StairBlock || block instanceof SlabBlock || state.is(Blocks.DIRT_PATH) || state.is(Blocks.FARMLAND);
            } else {
               return false;
            }
         } else {
            return false;
         }
      } else {
         return false;
      }
   }

   private void clearSoftBlockers(ServerLevel level) {
      BlockPos feet = this.citizen.blockPosition();
      Direction facing = this.citizen.getDirection();
      BlockPos[] spots = new BlockPos[]{feet, feet.above(), feet.relative(facing), feet.relative(facing).above(), feet.relative(facing).relative(facing)};

      for(BlockPos pos : spots) {
         BlockState state = level.getBlockState(pos);
         Block block = state.getBlock();
         if (block instanceof FenceGateBlock && !(Boolean)state.getValue(FenceGateBlock.OPEN)) {
            level.setBlock(pos, (BlockState)state.setValue(FenceGateBlock.OPEN, true), 3);
         } else {
            if (block instanceof DoorBlock) {
               DoorBlock door = (DoorBlock)block;
               if (!door.isOpen(state)) {
                  door.setOpen(this.citizen, level, state, pos, true);
                  continue;
               }
            }

            if (block == Blocks.SHORT_GRASS || block == Blocks.TALL_GRASS || block == Blocks.FERN || block == Blocks.LARGE_FERN || state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS)) {
               level.destroyBlock(pos, false);
            }
         }
      }

   }

   private boolean occupiedByOther(ServerLevel level, BlockPos pos) {
      AABB box = (new AABB(pos)).inflate(0.2);

      for(CitizenEntity other : level.getEntitiesOfClass(CitizenEntity.class, box, (entity) -> entity != this.citizen)) {
         if (other.blockPosition().equals(pos)) {
            return true;
         }
      }

      return false;
   }

   private void openBlockingDoors(ServerLevel level) {
      BlockPos feet = this.citizen.blockPosition();

      for(int dy = 0; dy <= 1; ++dy) {
         for(int dx = -2; dx <= 2; ++dx) {
            for(int dz = -2; dz <= 2; ++dz) {
               if (Math.abs(dx) + Math.abs(dz) <= 2) {
                  this.tryOpenDoor(level, feet.offset(dx, dy, dz));
               }
            }
         }
      }

   }

   private void tryOpenDoor(ServerLevel level, BlockPos pos) {
      BlockState state = level.getBlockState(pos);
      Block var5 = state.getBlock();
      if (var5 instanceof DoorBlock door) {
         if (!door.isOpen(state)) {
            door.setOpen(this.citizen, level, state, pos, true);
            return;
         }
      }

      if (state.getBlock() instanceof FenceGateBlock && !(Boolean)state.getValue(FenceGateBlock.OPEN)) {
         level.setBlock(pos, (BlockState)state.setValue(FenceGateBlock.OPEN, true), 3);
      }

   }

   private void closeDistantDoors(ServerLevel level) {
      if (this.shortPulse) {
         BlockPos feet = this.citizen.blockPosition();

         for(int dy = 0; dy <= 1; ++dy) {
            for(int dx = -4; dx <= 4; ++dx) {
               for(int dz = -4; dz <= 4; ++dz) {
                  int man = Math.abs(dx) + Math.abs(dz);
                  if (man >= 3 && man <= 5) {
                     BlockPos pos = feet.offset(dx, dy, dz);
                     BlockState state = level.getBlockState(pos);
                     AABB box = (new AABB(pos)).inflate(0.4);
                     if (level.getEntitiesOfClass(CitizenEntity.class, box).isEmpty()) {
                        Block var11 = state.getBlock();
                        if (var11 instanceof DoorBlock) {
                           DoorBlock door = (DoorBlock)var11;
                           if (door.isOpen(state)) {
                              door.setOpen(this.citizen, level, state, pos, false);
                              continue;
                           }
                        }

                        if (state.getBlock() instanceof FenceGateBlock && (Boolean)state.getValue(FenceGateBlock.OPEN)) {
                           level.setBlock(pos, (BlockState)state.setValue(FenceGateBlock.OPEN, false), 3);
                        }
                     }
                  }
               }
            }
         }

      }
   }

   private boolean trySidestep(ServerLevel level) {
      BlockPos here = this.citizen.blockPosition();
      int bias = Math.floorMod(this.citizen.getUUID().hashCode(), 4);

      for(int i = 0; i < 4; ++i) {
         Direction direction = Direction.from2DDataValue(bias + i & 3);
         BlockPos pos = here.relative(direction);
         if (this.canStand(level, pos) && !this.occupiedByOther(level, pos) && this.citizen.getNavigation().moveTo((double)pos.getX() + (double)0.5F, (double)pos.getY(), (double)pos.getZ() + (double)0.5F, 0.65)) {
            return true;
         }
      }

      return false;
   }

   private void fail(String reason) {
      if (this.state == CitizenGoal.State.MOVING_BUILD_STEP && this.target != null) {
         Level var3 = this.citizen.level();
         if (var3 instanceof ServerLevel) {
            ServerLevel failedLevel = (ServerLevel)var3;
            this.standBan.put(this.target.asLong(), failedLevel.getGameTime() + 1200L);
         }
      }

      if (!this.triedSidestep) {
         Level var7 = this.citizen.level();
         if (var7 instanceof ServerLevel) {
            ServerLevel level = (ServerLevel)var7;
            if (this.trySidestep(level)) {
               this.triedSidestep = true;
               this.progress.reset();
               this.travelTicks = 0;
               this.lastPosition = this.citizen.position();
               this.citizen.setActivity("让开一步，再走路");
               Civitas.LOGGER.info("Citizen {} sidestep at {} after: {} (target={})", new Object[]{this.citizen.citizenName(), this.citizen.blockPosition(), reason, this.target});
               return;
            }
         }
      }

      this.citizen.getNavigation().stop();
      if (this.state == CitizenGoal.State.MOVING_BUILD_STEP && this.targetBuilding != null && (this.targetBuilding.status == BuildingStatus.CONSTRUCTION || this.targetBuilding.status == BuildingStatus.UPGRADING)) {
         Level var8 = this.citizen.level();
         if (var8 instanceof ServerLevel) {
            ServerLevel stuckLevel = (ServerLevel)var8;
            if (this.openPathToSite(stuckLevel, this.targetBuilding)) {
               this.triedSidestep = false;
               this.travelTicks = 0;
               this.progress.reset();
               this.citizen.setActivity("通道被堵，先挖开挡路的方块");
               Civitas.LOGGER.info("Citizen {} opens sealed site path at {} after: {}", new Object[]{this.citizen.citizenName(), this.citizen.blockPosition(), reason});
               return;
            }
         }
      }

      if (this.state == CitizenGoal.State.MOVING_PICKUP && this.pickupDropId != null) {
         this.failedDropId = this.pickupDropId;
         Level var9 = this.citizen.level();
         long var10001;
         if (var9 instanceof ServerLevel) {
            ServerLevel failedLevel = (ServerLevel)var9;
            var10001 = failedLevel.getGameTime() + 2400L;
         } else {
            var10001 = 0L;
         }

         this.failedDropUntil = var10001;
         this.pickupDropId = null;
      }

      this.triedSidestep = false;
      this.clearingBlock = false;
      if (this.digBlocks != null) {
         debugDig = "fail:" + this.digIndex + "/" + this.digBlocks.size() + ":" + reason + ":at=" + this.citizen.blockPosition().toShortString();
      }

      if (this.digTarget != null) {
         this.banGather(this.digTarget);
         this.digTarget = null;
      }

      this.digBlocks = null;
      this.digStands = null;
      this.digIndex = 0;
      this.fetchSource = null;
      this.state = CitizenGoal.State.STUCK;
      this.actionTicks = 60;
      this.travelTicks = 0;
      this.progress.reset();
      this.citizen.setActivity("受阻：" + reason);
      this.citizen.adjustSatisfaction(-1);
      Civitas.LOGGER.warn("Citizen {} at {} stuck: {} (target={})", new Object[]{this.citizen.citizenName(), this.citizen.blockPosition(), reason, this.target});
   }

   public State debugState() {
      return this.state;
   }

   public String debugStateName() {
      return this.state.name();
   }

   public BlockPos debugTarget() {
      return this.target;
   }

   public BlockPos debugBuildTargetPos() {
      return this.buildTarget == null ? null : this.buildTarget.pos();
   }

   private void storeOrDrop(ServerLevel level, ItemStack stack) {
      if (stack != null && !stack.isEmpty()) {
         ItemStack leftover = this.citizen.addItem(stack);
         if (!leftover.isEmpty()) {
            Block.popResource(level, this.citizen.blockPosition(), leftover);
         }

      }
   }

   public String debugDetail() {
      PathNavigation nav = this.citizen.getNavigation();
      String var10000 = this.state.name();
      return var10000 + " tb=" + (this.targetBlock == null ? "-" : this.targetBlock.toShortString()) + " act=" + String.valueOf(this.blockAction) + " stuck=" + this.progress.stuckTicks() + " cd=" + this.decisionCooldown + " navDone=" + nav.isDone() + " navPath=" + (nav.getPath() == null ? "-" : "yes") + " ticks=" + this.citizen.tickCount + " sleeping=" + this.citizen.isSleeping() + " tgt=" + (this.target == null ? "-" : this.target.toShortString()) + " af=" + this.approachFails + " tt=" + this.travelTicks + " pos=" + this.citizen.blockPosition().toShortString() + " reach=" + String.valueOf(this.buildTarget == null ? "-" : CitizenBlocks.inReach(this.citizen, this.buildTarget.pos())) + " last=" + this.debugLast + " pending=" + (this.pendingBuildItem == null ? "-" : this.pendingBuildItem) + " site=" + (this.targetBuilding == null ? "-" : this.targetBuilding.id.toString().substring(0, 8)) + " dig=" + debugDig;
   }

   private void beginBreak(ServerLevel level, BlockPos pos, boolean thenPlace) {
      BlockState at = level.getBlockState(pos);
      if (at.is(BlockTags.LOGS)) {
         this.stashHand();
         if (this.citizen.getMainHandItem().isEmpty()) {
            CitizenTools.equipFromInventory(this.citizen, CitizenTools.Kind.AXE);
         }
      } else if (at.getDestroySpeed(level, pos) >= 1.0F) {
         this.stashHand();
         if (this.citizen.getMainHandItem().isEmpty()) {
            CitizenTools.equipFromInventory(this.citizen, CitizenTools.Kind.PICKAXE);
         }
      }

      this.breakForPlace = thenPlace;
      this.breakProgress = 0;
      this.targetBlock = pos;
      this.actionTicks = Math.max(1, CitizenBlocks.ticksToBreak(level, pos, at, this.citizen.getMainHandItem()));
      this.state = CitizenGoal.State.GATHERING;
      this.citizen.setActivity(thenPlace ? "先挖掉原方块" : "挖掘");
   }

   private void stashHand() {
      ItemStack hand = this.citizen.getMainHandItem();
      if (!hand.isEmpty()) {
         if (!(hand.getItem() instanceof DiggerItem)) {
            ItemStack copy = hand.copy();
            this.citizen.setMainHandItem(ItemStack.EMPTY);
            ItemStack leftover = this.citizen.addItem(copy);
            if (!leftover.isEmpty()) {
               this.citizen.setMainHandItem(leftover);
            }

         }
      }
   }

   private void continueDig(ServerLevel level, Town town) {
      if (this.digBlocks == null || this.digIndex >= this.digBlocks.size()) {
         debugDig = "done:" + this.digIndex;
         this.digTarget = null;
         this.digBlocks = null;
         this.digStands = null;
         this.digIndex = 0;
         this.digPairs = 0;
         this.citizen.setActivity("挖到石头了，去捡掉落物");
         this.breakForPlace = false;
         this.state = CitizenGoal.State.IDLE;
         this.decisionCooldown = 4;
         return;
      }

      BlockPos next = (BlockPos)this.digBlocks.get(this.digIndex);
      BlockState state = level.getBlockState(next);
      if (state.isAir() || state.canBeReplaced()) {
         ++this.digIndex;
         this.continueDig(level, town);
         return;
      }

      if (CitizenBlocks.inReach(this.citizen, next)) {
         this.beginBreak(level, next, false);
         return;
      }

      BlockPos stand = this.digStands != null && this.digIndex < this.digStands.size() ? (BlockPos)this.digStands.get(this.digIndex) : null;
      if (stand != null && !stand.equals(this.citizen.blockPosition())) {
         this.debugLast = "dig:walk:" + this.digIndex;
         debugDig = "walk:" + this.digIndex + "/" + this.digBlocks.size() + ":pairs=" + this.digPairs + ":stand=" + stand.toShortString() + ":n=" + next.toShortString() + ":eye=" + this.citizen.blockPosition().above().toShortString();
         this.citizen.setActivity("走进挖好的阶梯");
         this.beginMove(level, stand, CitizenGoal.State.MOVING_DIG);
         return;
      }

      this.debugLast = "dig:nostand:" + this.digIndex;
      debugDig = "no-stand:" + this.digIndex + "/" + this.digBlocks.size() + ":n=" + next.toShortString() + ":stand=" + String.valueOf(stand) + ":eye=" + this.citizen.blockPosition().above().toShortString();
      this.giveUpStep(level, town, "够不到阶梯那一格，先换一处");
   }

   private void tickBreak(ServerLevel level, Town town) {
      this.citizen.getNavigation().stop();
      if (this.targetBlock == null) {
         this.state = CitizenGoal.State.IDLE;
      } else {
         if (this.breakForPlace) {
            if (!this.checkBuildTarget(level, town)) {
               return;
            }

            if (TownStructures.equivalent(level.getBlockState(this.targetBlock), this.buildTarget.state())) {
               this.breakForPlace = false;
               this.state = CitizenGoal.State.MOVING_BUILD_STEP;
               return;
            }
         }

         if (!CitizenBlocks.inReach(this.citizen, this.targetBlock)) {
            if (!this.approachBlock(level, this.targetBlock, this.breakForPlace ? CitizenGoal.State.MOVING_BUILD_STEP : CitizenGoal.State.MOVING_GATHER)) {
               this.giveUpStep(level, town, "够不到目标，先换一格");
            }

         } else {
            BlockState before = level.getBlockState(this.targetBlock);
            ++this.breakProgress;
            boolean removed = CitizenBlocks.tickBreak(level, this.citizen, this.targetBlock, this.breakProgress, this.actionTicks);
            if (removed) {
               this.scaffoldCount = 0;
               if (this.digBlocks != null) {
                  ++this.digIndex;
                  debugDig = "dig:" + this.digIndex + "/" + this.digBlocks.size();
                  this.continueDig(level, town);
               } else if (this.keptGather != null) {
                  this.targetBlock = this.keptGather;
                  this.keptGather = null;
                  this.state = CitizenGoal.State.MOVING_GATHER;
                  this.decisionCooldown = 0;
                  this.citizen.setActivity("树叶清开了，去砍树干");
               } else {
                  if (before.is(BlockTags.LOGS)) {
                     this.noteReplantAfterLog(level, this.targetBlock, before);
                  }

                  if (this.breakForPlace && this.buildTarget != null && this.buildTarget.doorLower()) {
                     BlockPos above = this.buildTarget.pos().above();
                     BlockState upper = level.getBlockState(above);
                     if (!upper.isAir() && !upper.canBeReplaced() && !(upper.getBlock() instanceof DoorBlock)) {
                        this.beginBreak(level, above, true);
                        return;
                     }
                  }

                  if (this.breakForPlace && this.buildTarget != null && this.targetBuilding != null) {
                     this.finishPlaceAfterBreak(level, town);
                  } else {
                     this.citizen.setActivity("挖开了，去捡掉落物");
                     this.breakForPlace = false;
                     this.state = CitizenGoal.State.IDLE;
                     this.decisionCooldown = 4;
                  }
               }
            }
         }
      }
   }

   private void finishPlaceAfterBreak(ServerLevel level, Town town) {
      if (!this.checkBuildTarget(level, town)) return;
      String itemId = this.buildTarget.itemId();
      ItemStack hand = this.citizen.getMainHandItem();
      ResourceLocation needed = ResourceLocation.tryParse(itemId);
      boolean holding = needed != null && !hand.isEmpty() && BuiltInRegistries.ITEM.getKey(hand.getItem()).equals(needed);
      if (!holding) {
         this.stowHeld(level, town);
         if (!this.citizen.getMainHandItem().isEmpty()) {
            this.giveUpStep(level, town, "背包装满了，先收好工具");
            return;
         }

         hand = this.citizen.removeItem(itemId, 1);
         if (hand.isEmpty()) {
            this.state = CitizenGoal.State.IDLE;
            this.decisionCooldown = 10;
            this.breakForPlace = false;
            this.clearingBlock = false;
            return;
         }

         this.citizen.setMainHandItem(hand);
      }

      this.placeBuildStep(level, town, hand);
   }

   private boolean checkBuildTarget(ServerLevel level, Town town) {
      if (this.targetBuilding != null && town.buildings.get(this.targetBuilding.id) == this.targetBuilding
            && !this.targetBuilding.isOperational() && this.buildTarget != null) {
         BlockPos cell = this.buildTarget.pos();
         BlockState there = level.hasChunkAt(cell) ? level.getBlockState(cell) : null;
         // Opening a passage can clear a future doorway, but does not grant a placement lease.
         if (this.clearingBlock && this.openingPassage && there != null) {
            if (this.buildTarget.obstructedBy(there)) return true;
            if (this.buildTarget.doorLower()) {
               BlockState upper = level.getBlockState(cell.above());
               if (!upper.isAir() && !upper.canBeReplaced() && !(upper.getBlock() instanceof DoorBlock)) return true;
            }
         }
         if (ConstructionManager.ownsTarget(this.targetBuilding, this.buildTarget,
               this.citizen.getUUID(), level.getGameTime(), there)) return true;
      }
      this.citizen.getNavigation().stop();
      if (this.breakForPlace && this.targetBlock != null) {
         level.destroyBlockProgress(this.citizen.getId(), this.targetBlock, -1);
      }
      // Never deposit remotely when another builder takes over. Keep overflow in hand.
      this.stashHand();
      this.buildTarget = null;
      this.targetBuilding = null;
      this.target = null;
      this.breakForPlace = false;
      this.clearingBlock = false;
      this.openingPassage = false;
      this.state = State.IDLE;
      this.decisionCooldown = 5;
      this.debugLast = "build:claim-lost";
      this.citizen.setActivity("施工任务已变化，重新安排");
      return false;
   }

   private void placeBuildStep(ServerLevel level, Town town, ItemStack held) {
      this.breakForPlace = false;
      this.clearingBlock = false;
      CitizenBlocks.lookAt(this.citizen, this.buildTarget.pos());
      TownStructures.Placement result = TownStructures.placeTarget(level, this.targetBuilding, this.buildTarget);
      if (result == TownStructures.Placement.BLOCKED) {
         this.giveUpStep(level, town, "这一格暂时不能放置");
      } else {
         if (result.consumed()) {
            held.shrink(1);
            this.citizen.swing(InteractionHand.MAIN_HAND);
            SoundType sound = this.buildTarget.state().getSoundType();
            level.playSound((Player)null, this.buildTarget.pos(), sound.getPlaceSound(), SoundSource.BLOCKS, 1.0F, 1.0F);
            TownManager.addContribution(town, this.citizen, 1);
            CitizenEntity var10000 = this.citizen;
            String var10001 = this.shortName(this.buildTarget.itemId());
            var10000.setActivity("放置 " + var10001 + "（" + Math.round(this.targetBuilding.progress() * (double)100.0F) + "%）");
         }

         if (result.finished()) {
            TownManager.onBuildingCompleted(level, town, this.targetBuilding, this.citizen);
         }

         this.buildTarget = null;
         this.targetBuilding = null;
         this.state = CitizenGoal.State.IDLE;
         // Prefer cleaning climb litter before claiming the next cell.
         this.decisionCooldown = this.climbPads.isEmpty() ? 5 : 0;
         if (!this.climbPads.isEmpty()) {
            this.cleanupClimbPads(level);
         }
      }
   }

   /** Remember the stump so a dropped sapling/propagule can be planted after pickup. */
   void noteReplantAfterLog(ServerLevel level, BlockPos stump, BlockState log) {
      this.replants.remember(level, stump, saplingIdForLog(log));
   }

   private static String saplingIdForLog(BlockState log) {
      String path = BuiltInRegistries.BLOCK.getKey(log.getBlock()).getPath();
      if (path.endsWith("_stem")) {
         // Crimson/warped fungi — treat as nether wart block fungi, skip overworld sapling.
         return path.startsWith("warped") ? "minecraft:warped_fungus" : "minecraft:crimson_fungus";
      }
      if (path.startsWith("mangrove")) {
         return "minecraft:mangrove_propagule";
      }
      String wood = path.endsWith("_log") ? path.substring(0, path.length() - 4)
            : path.endsWith("_wood") ? path.substring(0, path.length() - 5) : "oak";
      if (wood.endsWith("_wood")) {
         wood = wood.substring(0, wood.length() - 5);
      }
      // stripped_oak → oak
      if (wood.startsWith("stripped_")) {
         wood = wood.substring("stripped_".length());
      }
      return "minecraft:" + wood + "_sapling";
   }

   /**
    * After chopping, pick up the sapling drop then plant it on the stump.
    * Returns true when the citizen is busy walking/planting.
    */
   boolean tryPendingReplant(ServerLevel level, Town town) {
      for (var task : this.replants.nearby(level, this.citizen.blockPosition())) {
         BlockPos stump = task.pos();
         BlockState plant = task.plant();
         if (!level.getBlockState(stump).isAir() || !plant.canSurvive(level, stump)
               || TownStructures.gatherForbidden(level, town, stump)) {
            this.replants.done(task);
            continue;
         }
         if (this.citizen.countItem(task.item()) == 0) continue;
         if (!CitizenBlocks.inReach(this.citizen, stump)) {
            BlockPos stand = this.findReachStand(level, stump, false, true);
            this.replants.defer(task, level.getGameTime());
            if (stand == null) continue;
            this.targetBlock = null;
            this.blockAction = null;
            this.citizen.setActivity("回去补种树苗");
            this.debugLast = "replant-walk:" + stump.toShortString();
            return this.beginMove(level, stand, State.MOVING_BLOCK);
         }
         ItemStack seed = this.citizen.removeItem(task.item(), 1);
         if (seed.isEmpty()) continue;
         if (!CitizenBlocks.place(level, this.citizen, stump, plant)) {
            this.storeOrDrop(level, seed);
            this.replants.defer(task, level.getGameTime());
            continue;
         }
         this.replants.done(task);
         this.citizen.setActivity("补种了树苗");
         this.debugLast = "replant:" + task.item();
         this.decisionCooldown = 6;
         this.state = State.IDLE;
         return true;
      }
      return false;
   }

   private boolean approachBlock(ServerLevel level, BlockPos block, State resume) {
      if (CitizenBlocks.inReach(this.citizen, block)) {
         this.approachFails = 0;
         return true;
      } else {
         if (block.equals(this.approachBlockPos)) {
            ++this.approachFails;
         } else {
            this.approachBlockPos = block.immutable();
            this.approachFails = 1;
         }

         if (resume == State.MOVING_BUILD_STEP && this.target != null) {
            // The path may finish one block below the requested stand. Do not
            // keep selecting the same ledge while the target is out of sight.
            this.standBan.put(this.target.asLong(), level.getGameTime() + 100L);
         }
         if (this.approachFails <= 4) {
            BlockPos stand = this.findReachStand(level, block, resume == State.MOVING_BUILD_STEP);
            if (stand == null) {
               return false;
            } else if (this.citizen.blockPosition().equals(stand)) {
               if (this.approachFails > 4) {
                  return false;
               } else {
                  this.trySidestep(level);
                  this.citizen.setActivity("换个站位再靠近");
                  return true;
               }
            } else {
               this.target = stand;
               this.beginMove(level, stand, resume);
               this.citizen.setActivity("走到方块跟前");
               return true;
            }
         } else {
            return this.tryScaffold(level, block) && CitizenBlocks.inReach(this.citizen, block);
         }
      }
   }

   private BlockPos findReachStand(ServerLevel level, BlockPos block) {
      return this.findReachStand(level, block, false);
   }

   private BlockPos findFetchStand(ServerLevel level, BlockPos chest) {
      if (!level.hasChunkAt(chest)) return null;
      // A distant container can be outside the navigator's search volume.
      // Use a visible staging cell now, prove the final route again near the box.
      return this.findReachStand(level, chest, false, true, true);
   }

   BlockPos findReachStand(ServerLevel level, BlockPos block, boolean allowLongHaul) {
      return this.findReachStand(level, block, allowLongHaul, allowLongHaul);
   }

   private BlockPos findReachStand(ServerLevel level, BlockPos block, boolean allowLongHaul, boolean exact) {
      return this.findReachStand(level, block, allowLongHaul, exact, allowLongHaul);
   }

   private BlockPos findReachStand(ServerLevel level, BlockPos block, boolean allowLongHaul, boolean exact, boolean stage) {
      List<BlockPos> candidates = new ArrayList<>();
      long now = level.getGameTime();
      // At five blocks above the feet the nearest face is 3.38 blocks above
      // eye level. Only builders with an exact route can use that smaller margin.
      int minDy = allowLongHaul ? -5 : -4;
      for (int dx = -4; dx <= 4; dx++) {
         for (int dz = -4; dz <= 4; dz++) {
            for (int dy = 4; dy >= minDy; dy--) {
               if (dx == 0 && dy == 0 && dz == 0) continue;
               BlockPos pos = block.offset(dx, dy, dz);
               double margin = allowLongHaul ? 0.35 : 1.5;
               if (level.hasChunkAt(pos) && CitizenBlocks.couldReach(pos, block, margin)
                     && (Long)this.standBan.getOrDefault(pos.asLong(), 0L) <= now
                     && (this.canStand(level, pos) || allowLongHaul && level.getBlockState(pos.below()).is(BlockTags.LOGS)
                           && bodyPassable(level.getBlockState(pos)) && bodyPassable(level.getBlockState(pos.above())))
                     && CitizenBlocks.clearSight(level, pos, block, this.citizen)) {
                  candidates.add(pos);
               }
            }
         }
      }

      // A tall wall can have more than 16 roof candidates. Do not spend the
      // entire path budget on inaccessible ledges before checking the floor.
      BlockPos feet = this.citizen.blockPosition();
      candidates.sort(Comparator.<BlockPos>comparingDouble(pos ->
            pos.distSqr(feet) + 4.0 * Math.abs(pos.getY() - feet.getY()))
            .thenComparingDouble(pos -> pos.distSqr(block)));
      int checks = 0;

      for(BlockPos pos : candidates) {
         ++checks;
         if (checks > 16) {
            break;
         }

         if (exact) {
            if (pos.equals(this.citizen.blockPosition())) {
               if (CitizenBlocks.inReach(this.citizen, block)) return pos;
               continue;
            }
            // A route ending one block below a ledge is not a route onto it.
            Path path = this.citizen.getNavigation().createPath(pos, 0);
            if (path != null && path.getEndNode() != null && path.getEndNode().asBlockPos().equals(pos)) {
               return pos;
            }
         } else if (this.walkableTo(level, pos)) {
            return pos;
         }
      }

      // Far from the cell with no proven route: keep a geometric stand so the
      // builder can still stage toward the site; reselect once within 24 blocks.
      if (stage && !candidates.isEmpty() && this.citizen.blockPosition().distSqr(block) > 24 * 24) {
         return candidates.getFirst();
      }

      return null;
   }

   private boolean avoidedStation(BlockPos pos) {
      return pos != null && this.citizen.level().getGameTime() < this.avoidedStations.getOrDefault(pos, Long.MIN_VALUE);
   }

   private boolean walkableTo(ServerLevel level, BlockPos pos) {
      if (this.citizen.blockPosition().distManhattan(pos) <= 1) {
         return true;
      } else {
         Path path = this.citizen.getNavigation().createPath(pos, 1);
         if (path == null) {
            return false;
         } else {
            Node end = path.getEndNode();
            return end != null && end.asBlockPos().distManhattan(pos) <= 1;
         }
      }
   }

   private static final List<String> CLIMB_PRIORITY = List.of(
         "minecraft:ladder", "minecraft:scaffolding", "minecraft:dirt", "minecraft:cobblestone");

   private String takeClimbMaterial(ServerLevel level) {
      for (String id : CLIMB_PRIORITY) {
         if (this.citizen.countItem(id) > 0) {
            return id;
         }
      }
      if (this.targetBuilding == null || !this.targetBuilding.hasSiteChest) {
         return null;
      }
      var reachable = this.reachableSiteChests(level, this.targetBuilding);
      for (String id : CLIMB_PRIORITY) {
         ItemStack pulled = TownStorage.extract(reachable, id, 8);
         if (pulled.isEmpty()) {
            continue;
         }
         this.storeOrDrop(level, pulled);
         TownManager.markDirty(level);
         return id;
      }
      return null;
   }

   /** Craft or fetch climb gear when a high cell has no stand. */
   private boolean ensureClimbGear(ServerLevel level, Town town, BuildingInstance site) {
      if (this.citizen.countItem("minecraft:ladder") > 0 || this.citizen.countItem("minecraft:scaffolding") > 0) {
         return false;
      }
      if (site != null && this.pullFromSiteChest(level, town, site, "minecraft:ladder", 8)) {
         this.debugLast = "climb-pull:ladder";
         return true;
      }
      if (site != null && this.pullFromSiteChest(level, town, site, "minecraft:scaffolding", 8)) {
         this.debugLast = "climb-pull:scaffolding";
         return true;
      }
      // Walk to a crafting table / make sticks→ladders via the normal supply path.
      if (this.startSupply(level, town, "minecraft:ladder", site)) {
         this.debugLast = "climb-supply:ladder";
         return true;
      }
      int crafted = MaterialGatherer.advanceInventorySteps(this.citizen, "minecraft:ladder");
      if (crafted > 0) {
         this.citizen.setActivity("合成梯子");
         this.decisionCooldown = 8;
         this.debugLast = "climb-craft:ladder";
         return true;
      }
      return false;
   }

   /**
    * Place ladders / scaffolding (dirt pads only as fallback) so a high wall cell
    * becomes reachable. Also true while crafting/fetching climb gear.
    */
   boolean prepareHighAccess(ServerLevel level, BuildingInstance site, BlockPos goal) {
      if (goal == null || site == null) {
         return false;
      }
      this.targetBuilding = site;
      BlockPos feet = this.citizen.blockPosition();
      if (goal.getY() < feet.getY() + 2) {
         return false;
      }
      Town town = this.citizen.town();
      if (this.takeClimbMaterial(level) == null && this.ensureClimbGear(level, town, site)) {
         return true;
      }
      boolean placed = false;
      for (int i = 0; i < 8; i++) {
         if (!this.tryScaffold(level, goal)) {
            break;
         }
         placed = true;
         if (this.findReachStand(level, goal, true) != null) {
            this.debugLast = "climb-stand:" + goal.toShortString();
            return true;
         }
      }
      return placed || this.findReachStand(level, goal, true) != null;
   }

   private boolean tryScaffold(ServerLevel level, BlockPos goal) {
      if (goal == null) {
         return false;
      }
      String fill = this.takeClimbMaterial(level);
      if (fill == null) {
         return false;
      }
      boolean climbAid = "minecraft:ladder".equals(fill) || "minecraft:scaffolding".equals(fill);
      int limit = climbAid ? 8 : 3;
      if (this.scaffoldCount >= limit) {
         return false;
      }
      if ("minecraft:ladder".equals(fill)) {
         if (this.placeLadderToward(level, goal)) {
            return true;
         }
         // No attachable wall face yet: fall back without wasting the climb budget.
         if (this.citizen.countItem("minecraft:scaffolding") > 0) {
            return this.placeScaffoldingToward(level, goal);
         }
         if (this.citizen.countItem("minecraft:dirt") > 0) {
            return this.placePadToward(level, goal, "minecraft:dirt");
         }
         if (this.citizen.countItem("minecraft:cobblestone") > 0) {
            return this.placePadToward(level, goal, "minecraft:cobblestone");
         }
         return false;
      }
      if ("minecraft:scaffolding".equals(fill)) {
         return this.placeScaffoldingToward(level, goal);
      }
      return this.placePadToward(level, goal, fill);
   }

   private boolean placeLadderToward(ServerLevel level, BlockPos goal) {
      BlockPos feet = this.citizen.blockPosition();
      // Climb column on the worker's side of the target cell.
      double dx = this.citizen.getX() - (goal.getX() + 0.5);
      double dz = this.citizen.getZ() - (goal.getZ() + 0.5);
      Direction out = Direction.getNearest((float) dx, 0.0F, (float) dz);
      if (out.getAxis() == Direction.Axis.Y) {
         out = Direction.NORTH;
      }
      List<Direction> sides = new ArrayList<>();
      sides.add(out);
      for (Direction dir : Direction.Plane.HORIZONTAL) {
         if (dir != out) {
            sides.add(dir);
         }
      }
      for (Direction face : sides) {
         BlockPos column = goal.relative(face);
         for (int y = feet.getY(); y < goal.getY(); y++) {
            BlockPos at = new BlockPos(column.getX(), y, column.getZ());
            BlockState cur = level.getBlockState(at);
            if (cur.is(Blocks.LADDER) || cur.is(Blocks.SCAFFOLDING)) {
               continue;
            }
            if (!cur.isAir() && !cur.canBeReplaced()) {
               break;
            }
            BlockPos behind = at.relative(face.getOpposite());
            if (!level.getBlockState(behind).isFaceSturdy(level, behind, face)) {
               continue;
            }
            if (!CitizenBlocks.inReach(this.citizen, at)) {
               return false;
            }
            BlockState ladder = Blocks.LADDER.defaultBlockState()
                  .setValue(LadderBlock.FACING, face)
                  .setValue(LadderBlock.WATERLOGGED, false);
            return this.placeClimbBlock(level, at, "minecraft:ladder", ladder, "架梯子登高");
         }
      }
      return false;
   }

   private boolean placeScaffoldingToward(ServerLevel level, BlockPos goal) {
      BlockPos feet = this.citizen.blockPosition();
      double dx = this.citizen.getX() - (goal.getX() + 0.5);
      double dz = this.citizen.getZ() - (goal.getZ() + 0.5);
      Direction out = Direction.getNearest((float) dx, 0.0F, (float) dz);
      if (out.getAxis() == Direction.Axis.Y) {
         out = Direction.NORTH;
      }
      BlockPos column = goal.relative(out);
      for (int y = feet.getY(); y < goal.getY(); y++) {
         BlockPos at = new BlockPos(column.getX(), y, column.getZ());
         BlockState cur = level.getBlockState(at);
         if (cur.is(Blocks.SCAFFOLDING) || cur.is(Blocks.LADDER)) {
            continue;
         }
         if (!cur.isAir() && !cur.canBeReplaced()) {
            break;
         }
         BlockState below = level.getBlockState(at.below());
         if (y > feet.getY() && !below.is(Blocks.SCAFFOLDING) && !walkableFloor(below) && !below.is(Blocks.LADDER)) {
            at = new BlockPos(column.getX(), feet.getY(), column.getZ());
            if (!level.getBlockState(at).isAir() && !level.getBlockState(at).canBeReplaced()) {
               return false;
            }
         }
         if (!CitizenBlocks.inReach(this.citizen, at)) {
            return false;
         }
         return this.placeClimbBlock(level, at, "minecraft:scaffolding",
               Blocks.SCAFFOLDING.defaultBlockState(), "搭脚手架登高");
      }
      return false;
   }

   private String stepMaterial() {
      if (this.citizen.countItem("minecraft:dirt") > 0) return "minecraft:dirt";
      if (this.citizen.countItem("minecraft:cobblestone") > 0) return "minecraft:cobblestone";
      return null;
   }

   private boolean validStep(ServerLevel level, BlockPos pad, BlockPos goal) {
      BlockPos top = pad.above();
      return level.hasChunkAt(pad) && !pad.equals(goal) && level.getBlockState(pad).isAir()
            && level.getBlockState(pad.below()).isFaceSturdy(level, pad.below(), Direction.UP)
            && level.noCollision(new AABB(pad)) && !this.citizen.getBoundingBox().intersects(new AABB(pad))
            && level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new AABB(pad)).isEmpty()
            && bodyPassable(level.getBlockState(top)) && bodyPassable(level.getBlockState(top.above()))
            && CitizenBlocks.couldReach(top, goal, 0.35) && CitizenBlocks.clearSight(level, top, goal, this.citizen);
   }

   // Approach the foot of the wall with the construction lease still active.
   // Never put a floating block at the worker's head when the wall is far away.
   private boolean planWorkStep(ServerLevel level, BlockPos goal) {
      if (this.stepMaterial() == null || goal.getY() < this.citizen.getBlockY() + 3
            || this.climbPads.size() >= 3) return false;
      List<BlockPos> pads = new ArrayList<>();
      for (BlockPos pos : BlockPos.betweenClosed(goal.offset(-3, -6, -3), goal.offset(3, -3, 3))) {
         if (this.validStep(level, pos, goal)) pads.add(pos.immutable());
      }
      pads.sort(Comparator.comparingDouble(pos -> pos.distSqr(this.citizen.blockPosition())));
      for (BlockPos pad : pads.stream().limit(8).toList()) {
         for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos approach = pad.relative(dir);
            if (!this.canStand(level, approach) || !CitizenBlocks.clearSight(level, approach, pad, this.citizen)) continue;
            Path path = this.citizen.getNavigation().createPath(approach, 0);
            if (path == null || path.getEndNode() == null || !approach.equals(path.getEndNode().asBlockPos())) continue;
            this.plannedPad = pad;
            this.debugLast = "climb-stage:" + pad.toShortString();
            this.citizen.setActivity("前往墙边搭设施工台阶");
            return this.beginMove(level, approach, State.MOVING_BUILD_STEP);
         }
      }
      return false;
   }

   private boolean placePadToward(ServerLevel level, BlockPos goal, String fill) {
      BlockPos feet = this.citizen.blockPosition();
      Block block = "minecraft:cobblestone".equals(fill) ? Blocks.COBBLESTONE : Blocks.DIRT;
      for (Direction dir : Direction.Plane.HORIZONTAL) {
         BlockPos pad = feet.relative(dir);
         if (this.validStep(level, pad, goal)
               && this.placeClimbBlock(level, pad, fill, block.defaultBlockState(), "垫一块再靠近")) return true;
      }
      return false;
   }

   private boolean placeClimbBlock(ServerLevel level, BlockPos placeAt, String fill, BlockState state, String activity) {
      if (placeAt == null) {
         return false;
      }
      if (!level.getBlockState(placeAt).isAir() && !level.getBlockState(placeAt).canBeReplaced()) {
         return false;
      }
      if (!CitizenBlocks.inReach(this.citizen, placeAt)) {
         return false;
      }
      ItemStack block = this.citizen.removeItem(fill, 1);
      if (block.isEmpty()) {
         return false;
      }
      ItemStack previous = this.citizen.getMainHandItem();
      this.citizen.setMainHandItem(block);
      boolean placed = CitizenBlocks.place(level, this.citizen, placeAt, state);
      this.citizen.setMainHandItem(previous);
      if (!placed) {
         this.storeOrDrop(level, block);
         return false;
      }
      ++this.scaffoldCount;
      // Dirt/cobble pads and scaffolding are temporary; ladders too once the cell is placed.
      if ("minecraft:dirt".equals(fill) || "minecraft:cobblestone".equals(fill)
            || "minecraft:scaffolding".equals(fill) || "minecraft:ladder".equals(fill)) {
         this.climbPads.add(placeAt.immutable());
         this.padMaterials.put(placeAt.immutable(), state.getBlock());
         if (this.targetBuilding != null) this.padSites.put(placeAt.immutable(), this.targetBuilding.id);
      }
      this.citizen.setActivity(activity);
      return true;
   }

   /**
    * Dig temporary climb pads after the high cell is placed. One block per call so
    * the worker can step off a pad before removing the one under their feet.
    */
   boolean cleanupClimbPads(ServerLevel level) {
      if (this.climbPads.isEmpty()) {
         return false;
      }
      BlockPos feet = this.citizen.blockPosition();
      this.climbPads.sort((a, b) -> Integer.compare(b.getY(), a.getY()));
      for (int i = 0; i < this.climbPads.size(); i++) {
         BlockPos pad = this.climbPads.get(i);
         if (!level.hasChunkAt(pad)) continue;
         BlockState state = level.getBlockState(pad);
         Block expected = this.padMaterials.get(pad);
         Town town = this.citizen.town();
         var site = town == null ? null : town.buildings.get(this.padSites.get(pad));
         if (expected == null || !state.is(expected)
               || this.padSites.containsKey(pad) && (site == null || site.corePos().distSqr(pad) > 64 * 64)) {
            this.forgetPad(pad);
            i--;
            continue;
         }
         // Never dig the block we are standing on or immediately below.
         if (pad.equals(feet) || pad.equals(feet.below())) {
            continue;
         }
         if (!CitizenBlocks.inReach(this.citizen, pad)) {
            if (level.getGameTime() < this.nextCleanupWalk) continue;
            BlockPos stand = this.findReachStand(level, pad, false, true);
            if (stand == null) continue;
            this.nextCleanupWalk = level.getGameTime() + 100;
            this.targetBlock = null;
            this.blockAction = null;
            this.citizen.setActivity("去拆临时垫块");
            this.debugLast = "climb-clean-walk:" + pad.toShortString();
            return this.beginMove(level, stand, State.MOVING_BLOCK);
         }
         if (!level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new AABB(pad.above())).isEmpty()
               || !level.destroyBlock(pad, true, this.citizen)) continue;
         this.forgetPad(pad);
         this.citizen.setActivity("拆掉临时垫块");
         this.debugLast = "climb-clean:" + pad.toShortString();
         this.decisionCooldown = 4;
         this.state = State.IDLE;
         return true;
      }
      // Only pads underfoot remain: step aside then retry next tick.
      if (this.climbPads.contains(feet.below()) || this.climbPads.contains(feet)) {
         for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos side = feet.relative(dir);
            if (!this.canStand(level, side)) side = side.below();
            if (this.canStand(level, side) && !this.climbPads.contains(side.below())) {
               this.targetBlock = null;
               this.blockAction = null;
               this.citizen.setActivity("让开垫块再拆");
               this.debugLast = "climb-clean-sidestep";
               return this.beginMove(level, side, State.MOVING_BLOCK);
            }
         }
      }
      return false;
   }

   private boolean scanOutward(ServerLevel level, Town town) {
      String looking = this.scoutItem == null ? this.pendingBuildItem : this.scoutItem;
      if (looking == null) {
         return false;
      }
      // Prefer a true nearest search over walking a sparse ring.
      BlockPos nearest = this.findNearestGather(level, town, looking, this.targetBuilding);
      if (nearest != null) {
         if (town != null) {
            town.rememberScout(nearest);
         }
         this.searchCursor = 0;
         this.scoutTries = 0;
         return this.startGather(level, town, looking, this.pendingBuildItem, this.targetBuilding);
      }
      this.searchCursor = 0;
      this.searchRadius = Math.min(64, Math.max(16, this.searchRadius + 8));
      if (this.searchRadius >= 64) {
         this.scoutTries = 6;
         this.citizen.setActivity("附近找不到 " + this.shortName(looking));
         return false;
      }
      this.citizen.setActivity("扩大范围找 " + this.shortName(looking));
      return false;
   }

   /**
    * Locate the nearest gatherable block: citizen → site/center → scout marks,
    * expanding radius. Never aims at town buildings or vanilla villages
    * ({@link TownStructures#gatherForbidden}).
    */
   private BlockPos findNearestGather(ServerLevel level, Town town, String gatherItemId, BuildingInstance site) {
      BlockPos feet = this.citizen.blockPosition();
      java.util.function.Predicate<BlockPos> excluded = pos -> this.bannedGather(pos) || this.ownFooting(pos);
      BlockPos hit = MaterialGatherer.findTarget(level, town, gatherItemId, feet, 48, excluded);
      if (hit != null) return hit;
      BlockPos origin = site != null ? site.corePos()
            : (town != null && town.center != null ? town.center : feet);
      if (!origin.equals(feet)) {
         hit = MaterialGatherer.findTarget(level, town, gatherItemId, origin, 56, excluded);
         if (hit != null) return hit;
      }
      if (town != null) {
         BlockPos mark = town.nearestScout(feet, 96.0D);
         if (mark != null) return MaterialGatherer.findTarget(level, town, gatherItemId, mark, 32, excluded);
      }
      return null;
   }

   private boolean startScout(ServerLevel level, Town town, String gatherItemId, String neededItemId, BuildingInstance site) {
      if (gatherItemId == null) {
         return false;
      }
      this.scoutItem = gatherItemId;
      this.pendingBuildItem = neededItemId == null ? gatherItemId : neededItemId;
      this.targetBuilding = site;
      // One more stationary nearest search before walking.
      BlockPos nearby = this.findNearestGather(level, town, gatherItemId, site);
      if (nearby != null) {
         this.scoutTries = 0;
         return this.startGather(level, town, gatherItemId, this.pendingBuildItem, site);
      }
      if (town != null && this.scoutTries >= 6) {
         this.scoutTries = 0;
         this.citizen.setActivity("附近找不到 " + this.shortName(gatherItemId) + "，先回镇");
         if (town.lastScoutNote + 2400L < level.getGameTime()) {
            town.lastScoutNote = level.getGameTime();
            TownManager.noteTown(level, town, "§e市民暂时找不到 " + this.shortName(gatherItemId) + "，会过一会儿再出去找。");
         }
         return town.center != null ? this.startTravel(level, town.center, State.MOVING_WANDER) : false;
      }
      ++this.scoutTries;
      BlockPos from = this.citizen.blockPosition();
      if (town != null && town.center != null && from.distSqr(town.center) > 6400.0D) {
         return this.startTravel(level, town.center, State.MOVING_WANDER);
      }
      // Walk straight to a remembered mark, or a fixed cardinal ring — never a random angle.
      BlockPos dest = null;
      if (town != null) {
         dest = town.nearestScout(from, 128.0D);
      }
      if (dest == null || dest.distSqr(from) < 64.0D) {
         int dist = 16 + this.scoutTries * 8;
         Direction[] dirs = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST,
               Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
         Direction dir = dirs[Math.floorMod(this.scoutTries - 1, dirs.length)];
         BlockPos tip = from.relative(dir, dist);
         int y = TownStructures.terrainTop(level, tip.getX(), tip.getZ());
         dest = new BlockPos(tip.getX(), y + 1, tip.getZ());
      } else {
         int y = TownStructures.terrainTop(level, dest.getX(), dest.getZ());
         dest = new BlockPos(dest.getX(), y + 1, dest.getZ());
      }
      this.searchRadius = Math.min(48, 16 + this.scoutTries * 8);
      this.searchCursor = 0;
      this.citizen.setActivity("前往最近资源区找 " + this.shortName(gatherItemId));
      this.debugLast = "scout-direct:" + dest.toShortString();
      return this.startTravel(level, dest, State.MOVING_SCOUT);
   }

   private boolean seekDrop(ServerLevel level) {
      ItemEntity best = null;
      double bestDist = (double)144.0F;
      long now = level.getGameTime();
      AABB box = this.citizen.getBoundingBox().inflate((double)12.0F, (double)4.0F, (double)12.0F);

      for(ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
         if (item.isAlive() && !item.hasPickUpDelay() && (!item.getUUID().equals(this.failedDropId) || now >= this.failedDropUntil)) {
            boolean food = CitizenBlocks.edible(item.getItem());
            if ((food || !CitizenBlocks.isPlayerDrop(item)) && (food || usefulDrop(item.getItem()))) {
               double dist = this.citizen.distanceToSqr(item);
               if (dist < bestDist) {
                  bestDist = dist;
                  best = item;
               }
            }
         }
      }

      if (best == null) {
         return false;
      } else if (bestDist < (double)0.5F) {
         return false;
      } else {
         this.pickupDropId = best.getUUID();
         BlockPos stand = best.blockPosition();
         this.citizen.setActivity("去捡掉落物");
         return this.startTravel(level, stand, CitizenGoal.State.MOVING_PICKUP);
      }
   }

   private static boolean usefulDrop(ItemStack stack) {
      if (stack != null && !stack.isEmpty()) {
         if (stack.getItem() instanceof DiggerItem) {
            return true;
         } else if (stack.getItem().components().has(DataComponents.FOOD)) {
            return true;
         } else {
            String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            return path.endsWith("_log") || path.endsWith("_planks") || path.endsWith("_sapling")
                  || path.equals("mangrove_propagule") || path.endsWith("_fungus") || path.equals("wheat_seeds")
                  || path.contains("ore") || path.startsWith("raw_") || path.equals("stick")
                  || path.equals("ladder") || path.equals("scaffolding") || path.equals("cobblestone") || path.equals("dirt") || path.equals("apple")
                  || path.equals("chest") || path.equals("crafting_table") || path.equals("furnace")
                  || path.equals("coal") || path.equals("charcoal");
         }
      } else {
         return false;
      }
   }

   private static enum State {
      IDLE,
      MOVING_EAT,
      EATING,
      MOVING_SLEEP,
      SLEEPING,
      MOVING_WORK,
      WORKING,
      MOVING_HAUL_PICKUP,
      MOVING_HAUL_DROP,
      MOVING_WANDER,
      WANDERING,
      STUCK,
      MOVING_MATERIALS,
      MOVING_CRAFT,
      MOVING_BUILD_STEP,
      MOVING_BUILD_FETCH,
      MOVING_SITE_PULL,
      MOVING_GATHER,
      MOVING_BLOCK,
      MOVING_DEPOSIT,
      MOVING_MERCHANT_PICKUP,
      MOVING_MERCHANT_DROP,
      MOVING_MERCHANT_BANK,
      MOVING_SCOUT,
      MOVING_DIG,
      MOVING_PICKUP,
      GATHERING;

      // $FF: synthetic method
      private static State[] $values() {
         return new State[]{IDLE, MOVING_EAT, EATING, MOVING_SLEEP, SLEEPING, MOVING_WORK, WORKING, MOVING_HAUL_PICKUP, MOVING_HAUL_DROP, MOVING_WANDER, WANDERING, STUCK, MOVING_MATERIALS, MOVING_CRAFT, MOVING_BUILD_STEP, MOVING_BUILD_FETCH, MOVING_SITE_PULL, MOVING_GATHER, MOVING_BLOCK, MOVING_DEPOSIT, MOVING_MERCHANT_PICKUP, MOVING_MERCHANT_DROP, MOVING_MERCHANT_BANK, MOVING_SCOUT, MOVING_DIG, MOVING_PICKUP, GATHERING};
      }
   }

   private static enum BlockAction {
      MINE,
      LUMBER,
      PLACE_CHEST,
      PLACE_TABLE,
      PLACE_FURNACE;

      // $FF: synthetic method
      private static BlockAction[] $values() {
         return new BlockAction[]{MINE, LUMBER, PLACE_CHEST, PLACE_TABLE, PLACE_FURNACE};
      }
   }
}
