package dev.kizuna.meridian.human.fabric;

import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 练身器械：石锁（举石锁用，拿在手里是物品，放在地上是方块）和铁砂盆（铁砂掌用，放在地上对着插掌）。
 * 两样都是有形的方块模型（不是整块），物品栏里用 2D 图标，手里和地上用同一个 3D 模型。
 */
public final class HumanTrainingProps {
    public static final Identifier STONE_LOCK_ID =
            Identifier.fromNamespaceAndPath(HumanWhetstone.NAMESPACE, "stone_lock");
    public static final Identifier SAND_BASIN_ID =
            Identifier.fromNamespaceAndPath(HumanWhetstone.NAMESPACE, "sand_basin");
    /** 举石锁要手里拿着的物品（方块物品同名）。 */
    public static final TagKey<Item> STONE_LOCKS = TagKey.create(Registries.ITEM,
            Identifier.fromNamespaceAndPath(HumanWhetstone.NAMESPACE, "stone_locks"));
    /** 铁砂掌认的砂盆；功法目录的 block_tags 写这个标签。 */
    public static final TagKey<Block> SAND_BASINS = TagKey.create(Registries.BLOCK,
            Identifier.fromNamespaceAndPath(HumanWhetstone.NAMESPACE, "sand_basins"));
    /** 踏阶认的台阶方块（默认原版全部台阶）；高度另查，只有下半砖算。 */
    public static final TagKey<Block> DRILL_STEPS = TagKey.create(Registries.BLOCK,
            Identifier.fromNamespaceAndPath(HumanWhetstone.NAMESPACE, "drill_steps"));
    // 外形按模型外框取（像素）：石锁锁身 3~13、高 12.5（含提梁）；砂盆八角外沿 1~15、高 6.75。
    private static final VoxelShape STONE_LOCK_SHAPE = Shapes.or(Block.box(3, 0, 4.5, 13, 6.5, 11.5),
            Block.box(4.5, 6.5, 6.75, 11.5, 12.5, 9.25));
    private static final VoxelShape SAND_BASIN_SHAPE = Block.box(1, 0, 1, 15, 6.75, 15);
    // 硬度：石锁同石头，砂盆同陶（赤陶）。
    private static final float STONE_STRENGTH = 1.5F;
    private static final float CLAY_STRENGTH = 1.25F;
    private static final int STONE_LOCK_STACK = 1;
    private static final int SAND_BASIN_STACK = 16;
    public static final Block STONE_LOCK = block(STONE_LOCK_ID, STONE_LOCK_SHAPE, BlockBehaviour.Properties.of()
            .mapColor(MapColor.STONE).instrument(NoteBlockInstrument.BASEDRUM).requiresCorrectToolForDrops()
            .strength(STONE_STRENGTH).sound(SoundType.STONE));
    public static final Block SAND_BASIN = block(SAND_BASIN_ID, SAND_BASIN_SHAPE, BlockBehaviour.Properties.of()
            .mapColor(MapColor.TERRACOTTA_RED).instrument(NoteBlockInstrument.BASEDRUM).requiresCorrectToolForDrops()
            .strength(CLAY_STRENGTH).sound(SoundType.DECORATED_POT));
    public static final Item STONE_LOCK_ITEM = item(STONE_LOCK_ID, STONE_LOCK, STONE_LOCK_STACK);
    public static final Item SAND_BASIN_ITEM = item(SAND_BASIN_ID, SAND_BASIN, SAND_BASIN_STACK);

    private HumanTrainingProps() {
        // 只有静态注册。
    }

    static void initialize() {
        // 触发静态注册；放进原版「功能方块」页。
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register(output -> {
            output.accept(STONE_LOCK_ITEM);
            output.accept(SAND_BASIN_ITEM);
        });
    }

    private static Block block(Identifier id, VoxelShape shape, BlockBehaviour.Properties properties) {
        // 不挡光、不剔除相邻面（模型不是整块）。
        var key = ResourceKey.create(Registries.BLOCK, id);
        return Registry.register(BuiltInRegistries.BLOCK, key,
                new TrainingPropBlock(properties.noOcclusion().setId(key), shape));
    }

    private static Item item(Identifier id, Block block, int stack) {
        // 方块物品用方块的翻译键，语言文件只写 block.* 一份。石锁一次只拿得动一个。
        var key = ResourceKey.create(Registries.ITEM, id);
        return Registry.register(BuiltInRegistries.ITEM, key,
                new BlockItem(block, new Item.Properties().setId(key).useBlockDescriptionPrefix().stacksTo(stack)));
    }

    /** 有朝向的器械方块：放下时正面朝着放的人，外形左右对称，朝向不改变碰撞。 */
    static final class TrainingPropBlock extends Block {
        static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;
        private final VoxelShape shape;
        private final VoxelShape turned;

        TrainingPropBlock(BlockBehaviour.Properties properties, VoxelShape shape) {
            super(properties);
            // 默认朝北；朝东西时用转 90° 的外形，两种都先算好。
            this.shape = shape;
            this.turned = rotated(shape);
            registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
        }

        @Override
        public BlockState getStateForPlacement(BlockPlaceContext context) {
            // 正面朝向放置的人。
            return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
        }

        @Override
        protected BlockState rotate(BlockState state, Rotation rotation) {
            // 结构旋转时朝向跟着转。
            return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
        }

        @Override
        protected BlockState mirror(BlockState state, Mirror mirror) {
            // 结构镜像按朝向换算成旋转。
            return state.rotate(mirror.getRotation(state.getValue(FACING)));
        }

        @Override
        protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
            // 朝东西时把外形绕竖轴转 90°（只换 x、z）。
            return state.getValue(FACING).getAxis() == Direction.Axis.Z ? shape : turned;
        }

        private static VoxelShape rotated(VoxelShape shape) {
            // 外形都是轴对齐的盒子，转 90° 就是把每个盒子的 x、z 对调。
            VoxelShape[] result = {Shapes.empty()};
            shape.forAllBoxes((minX, minY, minZ, maxX, maxY, maxZ) ->
                    result[0] = Shapes.or(result[0], Shapes.box(minZ, minY, minX, maxZ, maxY, maxX)));
            return result[0];
        }

        @Override
        protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            // 唯一的方块状态是水平朝向。
            builder.add(FACING);
        }
    }
}
