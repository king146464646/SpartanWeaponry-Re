package org.xiyu.spartanweaponryunofficial.entity.projectile;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.NotNull;
import org.xiyu.spartanweaponryunofficial.init.ModCriteriaTriggers;
import org.xiyu.spartanweaponryunofficial.init.ModEnchantments;
import org.xiyu.spartanweaponryunofficial.init.ModEntities;
import org.xiyu.spartanweaponryunofficial.init.ModSounds;

public class BoomerangEntity extends ThrowingWeaponEntity {
    private static final EntityDataAccessor<Boolean> DATA_BOOMERANG_RETURNING =
            SynchedEntityData.defineId(BoomerangEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_MAX_DISTANCE =
            SynchedEntityData.defineId(BoomerangEntity.class, EntityDataSerializers.FLOAT);

    protected static final String NBT_RETURN_POSITION = "ReturnPosition";
    protected static final String NBT_X = "X";
    protected static final String NBT_Y = "Y";
    protected static final String NBT_Z = "Z";
    protected static final String NBT_RETURNING = "Returning";
    protected static final String NBT_DISTANCE_TO_RETURN = "DistanceToReturn";

    public static final double DISTANCE_TO_RETURN = 5.0d;
    protected final double MAX_VELOCITY = 2.0d;
    protected final double ACCELERATION = 0.1d;

    protected final int TICKS_PER_SOUND = 5;

    protected Vec3 returnPos = null;
    protected double maxDistance = DISTANCE_TO_RETURN;
    protected int ticksUntilSound = 0;

    protected boolean affectedByWaterDrag = true;

    protected int caughtItems = 0;
    protected boolean hasBounced = false;

    protected final Set<Integer> hitEntities = new HashSet<>();

    protected static final int MAX_BLOCK_BOUNCES = 6;
    protected int bounceCount = 0;

    protected static final Predicate<Entity> ITEMS_AND_XP =
            EntitySelector.NO_SPECTATORS.and(
                    (entity) ->
                            entity.getType() == EntityType.EXPERIENCE_ORB
                                    || entity instanceof ItemEntity);

    public BoomerangEntity(EntityType<? extends ThrowingWeaponEntity> type, Level level) {
        super(type, level);
        this.initEntity();
    }

    public BoomerangEntity(Level level, double x, double y, double z, ItemStack weapon) {
        super(ModEntities.BOOMERANG.get(), level, x, y, z, weapon);
        this.initEntity();
    }

    public BoomerangEntity(Level level, LivingEntity shooter, ItemStack weapon) {
        super(ModEntities.BOOMERANG.get(), shooter, level, weapon);
        this.initEntity();
    }

    protected void initEntity() {
        this.setNoGravity(true);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.@NotNull Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_BOOMERANG_RETURNING, false);
        builder.define(DATA_MAX_DISTANCE, (float) DISTANCE_TO_RETURN);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (DATA_BOOMERANG_RETURNING.equals(key)) {
            boolean returning = this.getEntityData().get(DATA_BOOMERANG_RETURNING);
            this.isReturning = returning;
            this.setNoPhysics(returning);
            if (returning) {
                this.inGround = false;
            } else {
                this.returnPos = null;
                this.playedReturnSound = false;
            }
        } else if (DATA_MAX_DISTANCE.equals(key)) {
            this.maxDistance = this.getEntityData().get(DATA_MAX_DISTANCE);
        }
    }

    protected void setReturnPosition(Entity shooter) {
        if (shooter != null)
            this.returnPos =
                    new Vec3(
                            shooter.getX(),
                            shooter.getY() + (shooter.getEyeHeight() * 0.9d) - 0.1d,
                            shooter.getZ());
    }

    public void setDistanceToReturn(double distance) {
        this.maxDistance = distance;
        this.getEntityData().set(DATA_MAX_DISTANCE, (float) distance);
    }

    private boolean isBoomerangReturning() {
        return this.getEntityData().get(DATA_BOOMERANG_RETURNING);
    }

    private void setBoomerangReturning(boolean returning) {
        if (this.level().isClientSide) return;
        this.isReturning = returning;
        this.getEntityData().set(DATA_BOOMERANG_RETURNING, returning);
        this.setNoPhysics(returning);
        if (returning) this.inGround = false;
    }

    private void clearBoomerangReturnState() {
        this.setBoomerangReturning(false);
        this.returnPos = null;
        this.playedReturnSound = false;
    }

    @Override
    public void tick() {
        Level level = this.level();
        Entity owner = this.getOwner();
        Vec3 startPos = this.position();

        if (!level.isClientSide && this.tickCount > 200) {
            if (this.pickup == AbstractArrow.Pickup.ALLOWED) this.dropAsItem();
            this.discard();
            return;
        }

        // Check for spectator BEFORE calling super.tick() to prevent parent class from interfering
        if (!level.isClientSide && owner != null && owner.isSpectator()) {
            // Owner is spectating - stop all returning behavior and let it drop
            if (this.isNoGravity()) this.setNoGravity(false);
            this.clearBoomerangReturnState();
            // Still need to call super.tick() for basic physics, but we've cleared the return state
        }

        super.tick();

        if (!level.isClientSide
                && this.isBoomerangReturning()
                && this.isNoPhysics()
                && !this.isRemoved()) {
            EntityHitResult hitResult =
                    ProjectileUtil.getEntityHitResult(
                            level,
                            this,
                            startPos,
                            this.position(),
                            this.getBoundingBox()
                                    .expandTowards(startPos.subtract(this.position()))
                                    .inflate(1.0d),
                            this::canHitEntity);
            if (hitResult != null) {
                this.hitTargetOrDeflectSelf(hitResult);
                if (this.isRemoved()) return;
            }
        }

        if (!level.isClientSide
                && owner != null
                && !owner.isSpectator()
                && !this.isBoomerangReturning()
                && this.isInsideSolidBlock(level)) {
            this.setNoGravity(true);
            this.setBoomerangReturning(true);
        }

        // Do nothing more if the Boomerang is in the ground
        if (this.inGround && !this.isBoomerangReturning()) {
            if (!level.isClientSide) this.clearBoomerangReturnState();
            this.setDeltaMovement(Vec3.ZERO);
            this.setNoPhysics(false);
            this.setNoGravity(false);
            this.xRotO = this.getXRot();
            this.yRotO = this.getYRot();
            return;
        }

        // Skip return logic if owner is spectator (double check after super.tick)
        if (owner != null && owner.isSpectator()) {
            return;
        }

        // Update the return position, accounting the player's movement
        this.setReturnPosition(owner);

        // Get the distance between this entity and the shooter
        double distance = -1.0d;
        if (this.returnPos != null) distance = this.returnPos.distanceTo(this.position());

        // Check that the Boomerang is still in flight (either going out or coming back)
        if (this.isNoGravity()) {
            boolean reachedOwner =
                    distance >= 0.0d && distance < 1.0d && this.isBoomerangReturning();
            if (reachedOwner) {
                if (!level.isClientSide
                        && owner instanceof Player player
                        && this.attemptCatch(player)) return;
                if (level.isClientSide) {
                    this.setDeltaMovement(Vec3.ZERO);
                    return;
                }
            }

            // Start dropping when the boomerang is close to the player and when it's returning
            // Or if it's return position is invalid
            if (!level.isClientSide
                    && (reachedOwner
                            || (this.isInWater() && this.waterInertia <= 0.0f)
                            || this.returnPos == null)) {
                this.setNoGravity(false);
                this.clearBoomerangReturnState();
            }
            if (!level.isClientSide && distance > this.maxDistance && !this.isBoomerangReturning())
                this.setBoomerangReturning(true);

            // Override motion for Boomerang when returning to the thrower
            if (this.isBoomerangReturning() && this.returnPos != null) {
                Vec3 distanceVec = this.position().subtract(this.returnPos);
                double length = distanceVec.length();
                int loyalty = this.getEntityData().get(DATA_RETURN);
                boolean flyingBack = this.getDeltaMovement().dot(distanceVec.scale(-1.0d)) > 0.0d;

                // Fly towards the player when close enough.
                if (length < 5.0d) {
                    double speed = 1.0d + 0.15d * (double) loyalty;
                    this.setDeltaMovement(
                            -distanceVec.x / length * speed,
                            -distanceVec.y / length * speed,
                            -distanceVec.z / length * speed);
                } else {
                    double acceleration =
                            this.ACCELERATION
                                    * (flyingBack ? 1.0d + 0.5d * (double) loyalty : 1.0d);
                    Vec3 motion =
                            this.getDeltaMovement()
                                    .add(
                                            -acceleration * (distanceVec.x / length),
                                            -acceleration * (distanceVec.y / length),
                                            -acceleration * (distanceVec.z / length));
                    this.setDeltaMovement(motion);
                }
            }

            // Attempt to catch the first item the boomerang finds
            ItemStack weaponItem = this.getWeaponItem();
            int collectorangLevel =
                    ModEnchantments.getLevel(
                            level.registryAccess(), ModEnchantments.COLLECTORANG, weaponItem);
            if (this.caughtItems < collectorangLevel) {
                AABB aabb = this.getBoundingBox().inflate(1.0d, 1.0d, 1.0d);
                List<Entity> catchableEntities = level.getEntities(this, aabb, ITEMS_AND_XP);
                if (!catchableEntities.isEmpty()) {
                    for (Entity entity : catchableEntities) {
                        entity.startRiding(this, true);
                        this.caughtItems++;

                        if (this.caughtItems >= collectorangLevel) break;
                    }
                }
            }

            // Play the sound every 5 ticks
            if (this.ticksUntilSound <= 0 && !this.isNoPhysics()) {
                this.ticksUntilSound = this.TICKS_PER_SOUND;
                if (!level.isClientSide)
                    level.playSound(
                            null,
                            this.getX(),
                            this.getY(),
                            this.getZ(),
                            this.getFlySound(),
                            SoundSource.NEUTRAL,
                            2.0f,
                            0.5f);
            }

            --this.ticksUntilSound;
        }
        if (level.isClientSide && !this.inGround) {
            level.addParticle(
                    ParticleTypes.CRIT, this.getX(), this.getY(), this.getZ(), 0.0D, 0.0D, 0.0D);
        }
    }

    private boolean isInsideSolidBlock(Level level) {
        Vec3 pos = this.position();
        BlockPos blockPos = this.blockPosition();
        BlockState state = level.getBlockState(blockPos);
        if (state.isAir()) return false;

        VoxelShape shape = state.getCollisionShape(level, blockPos);
        if (shape.isEmpty()) return false;

        for (AABB box : shape.toAabbs()) {
            if (box.move(blockPos).contains(pos)) return true;
        }
        return false;
    }

    @Override
    protected void doPostHurtEffects(@NotNull LivingEntity living) {
        // If this hits any entity, return back to the thrower.
        this.setBoomerangReturning(true);
    }

    @Override
    protected void onHitBlock(BlockHitResult hitResult) {
        // Bounce off the block surface and return when hitting a block, but only when not returning
        // Note: This will mean that the Boomerang will no longer activate buttons or pressure
        // plates... (unless they are not moving in flight in front of it)
        if (this.isNoGravity()) {
            Level level = this.level();

            BlockPos blockPos = hitResult.getBlockPos();
            BlockState blockState = level.getBlockState(blockPos);

            Vec3i faceNormali = hitResult.getDirection().getNormal();
            Vec3 faceNormal =
                    new Vec3(faceNormali.getX(), faceNormali.getY(), faceNormali.getZ())
                            .normalize();
            Vec3 motion = this.getDeltaMovement();

            Vec3 reflect =
                    motion.subtract(faceNormal.scale(2.0d * motion.dot(faceNormal))).scale(0.75d);

            double outward = reflect.dot(faceNormal);
            if (outward < 0.05d) {
                reflect = reflect.add(faceNormal.scale(0.05d - outward));
            }
            this.setDeltaMovement(reflect);
            this.hasBounced = true;

            double offset = Math.max(this.getBbWidth() * 0.5d, 0.05d) + 0.01d;
            Vec3 hitPos = hitResult.getLocation();
            this.setPos(
                    hitPos.x + faceNormal.x * offset,
                    hitPos.y + faceNormal.y * offset,
                    hitPos.z + faceNormal.z * offset);

            this.playSound(
                    this.getBounceSound(), 1.0f, 2.2f / this.random.nextFloat() * 0.2f + 0.9f);

            // Do Block collision logic with projectiles (e.g. Set the projectile on fire, etc.)
            if (!blockState.isAir()) blockState.onProjectileHit(level, blockState, hitResult, this);

            if (++this.bounceCount >= MAX_BLOCK_BOUNCES) {
                if (!level.isClientSide) this.setBoomerangReturning(true);
            }
        } else {
            super.onHitBlock(hitResult);
        }
    }

    @Override
    protected boolean canHitEntity(Entity entity) {
        if (this.isBoomerangReturning()) {
            Entity owner = this.getOwner();
            if (owner != null && entity.is(owner)) return super.canHitEntity(entity);
            if (this.hitEntities.contains(entity.getId())) return false;
            return entity.canBeHitByProjectile();
        }
        return super.canHitEntity(entity);
    }

    @SuppressWarnings("unchecked")
    @Override
    protected void onHitEntity(EntityHitResult hitResult) {
        boolean wasReturning = this.isBoomerangReturning();
        super.onHitEntity(hitResult);

        this.hitEntities.add(hitResult.getEntity().getId());

        Entity entity = hitResult.getEntity();
        if (entity instanceof LivingEntity livingEntity && livingEntity.isDeadOrDying()) {
            Entity owner = this.getOwner();
            if (owner instanceof ServerPlayer serverPlayer) {
                if (this.hasBounced) {
                    ModCriteriaTriggers.BOOMERANG_BOUNCE_KILL.get().trigger(serverPlayer);
                }
                if (wasReturning) {
                    ModCriteriaTriggers.BOOMERANG_RETURN_KILL.get().trigger(serverPlayer);
                }
            }
        }
    }

    // Used for showing items picked up by the boomerang
    public double getPassengersRidingOffset() {
        return 0.0d;
    }

    @Override
    protected void positionRider(@NotNull Entity entityIn, Entity.@NotNull MoveFunction moveIn) {
        if (this.hasPassenger(entityIn)) {
            List<Entity> passengers = this.getPassengers();
            for (int i = 0; i < passengers.size(); i++) {
                if (entityIn == passengers.get(i)) {
                    double yOff = this.getY() + this.getPassengersRidingOffset() + (i * 0.5d);
                    moveIn.accept(entityIn, this.getX(), yOff, this.getZ());
                    break;
                }
            }
        }
    }

    @Override
    public void readAdditionalSaveData(@NotNull CompoundTag compound) {
        super.readAdditionalSaveData(compound);

        if (compound.contains(this.NBT_RETURN_POSITION)) {
            double x, y, z;
            CompoundTag returnPosNBT = compound.getCompound(this.NBT_RETURN_POSITION);

            if (!returnPosNBT.isEmpty()) {
                x = returnPosNBT.getDouble(this.NBT_X);
                y = returnPosNBT.getDouble(this.NBT_Y);
                z = returnPosNBT.getDouble(this.NBT_Z);

                this.returnPos = new Vec3(x, y, z);
            } else this.returnPos = null;

            this.maxDistance = compound.getDouble(this.NBT_DISTANCE_TO_RETURN);
        } else this.returnPos = null;

        this.setBoomerangReturning(compound.getBoolean(this.NBT_RETURNING));
    }

    @Override
    public void addAdditionalSaveData(@NotNull CompoundTag compound) {
        super.addAdditionalSaveData(compound);

        if (this.returnPos != null) {
            CompoundTag returnPosNBT = new CompoundTag();
            returnPosNBT.putDouble(this.NBT_X, this.returnPos.x);
            returnPosNBT.putDouble(this.NBT_Y, this.returnPos.y);
            returnPosNBT.putDouble(this.NBT_Z, this.returnPos.z);
            compound.put(this.NBT_RETURN_POSITION, returnPosNBT);
            compound.putDouble(this.NBT_DISTANCE_TO_RETURN, this.maxDistance);
        } else compound.remove(this.NBT_RETURN_POSITION);

        compound.putBoolean(this.NBT_RETURNING, this.isBoomerangReturning());
    }

    @Override
    protected boolean canBeCaughtInMidair(Entity shooter, Entity entityHit) {
        // Only the shooter can catch the Boomerang
        return shooter.is(entityHit);
    }

    @Override
    protected boolean hasSelfManagedReturn() {
        return true;
    }

    @Override
    protected @NotNull SoundEvent getDefaultHitGroundSoundEvent() {
        return ModSounds.BOOMERANG_HIT_GROUND.get();
    }

    @Override
    protected SoundEvent getMobHitSound() {
        return ModSounds.BOOMERANG_HIT_MOB.get();
    }

    protected SoundEvent getFlySound() {
        return ModSounds.BOOMERANG_FLY.get();
    }

    protected SoundEvent getBounceSound() {
        return ModSounds.BOOMERANG_BOUNCE.get();
    }
}
