package dev.kizuna.meridian.autoattack;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniqueExploitScope;
import dev.kizuna.meridian.technique.fabric.world.TechniqueWeaponLengths;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.BindingOutcome;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Category;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.KnownTechnique;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetDistanceBand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueProgress;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueBinding;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import dev.kizuna.meridian.technique.server.TechniqueAvailability;
import dev.kizuna.meridian.technique.server.TechniqueBinder;
import dev.kizuna.meridian.technique.server.TechniqueHeldItems;
import dev.kizuna.meridian.technique.server.TechniqueHost;
import dev.kizuna.meridian.technique.server.TechniqueKnowledge;
import dev.kizuna.meridian.technique.server.TechniqueRegistry;
import dev.kizuna.meridian.technique.server.TechniqueSelector;
import dev.kizuna.meridian.technique.server.TechniqueState;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/**
 * 给玩家造一份 {@link TechniqueSelector} 的情境，再用生物选功法的同一个算法挑一式；本类不评分、不排优先级。
 * 读的都是功法库和 Framework 的公开接口：已学与天生式、身体绑定、持物、费用和做功预检、冷却、承接进度、兵器长度。
 */
final class SelectorReadout {
    /** 腿部肌肉的组织标签：身体数据里的标签，选式提示里的「出腿最低腿力」按这些肌肉的有效力量合计。 */
    static final String LEG_MUSCLE = "human:leg_muscle";
    private static final double TICKS_PER_SECOND = 20;
    /** 目标距离分档，和类人选式同一口径。 */
    private static final double NEAR_DISTANCE = 8;
    private static final double MEDIUM_DISTANCE = 16;

    private SelectorReadout() {
        // 只有静态入口。
    }

    /** 挑式结果：挑出一式、正在施放且没有能接上的、或者没有能出的。 */
    sealed interface Choice permits Chosen, Busy, Nothing, Unlearned, OutOfReach { }

    record Chosen(TechniqueReference technique) implements Choice { }

    record Busy() implements Choice { }

    record Nothing() implements Choice { }

    /** 学会的式里没有一式是攻击类：玩家还没学会能打的式（新角色只有守式）。 */
    record Unlearned() implements Choice { }

    /** 有攻击类的式，目标再近一些就能出：目标太远、够不着。 */
    record OutOfReach() implements Choice { }

    /** 试「再近一些能不能出」时每次往近处挪的步长（米）。 */
    private static final double REACH_PROBE_STEP = 0.5;

    static Choice choose(ServerPlayer player, LivingEntity target, TechniqueHost.Inspection inspection, long seed) {
        // 所有候选都来自玩家自己的身体；挑不出时区分「正在放、等它走完」和「没有能出的」。
        TechniqueRegistry registry = TechniqueFabric.service().registry();
        BodySnapshot body = inspection.body();
        TechniqueProgress progress = TechniqueState.read(body);
        List<KnownTechnique> known = known(registry, body, progress);
        Map<TechniqueReference, BindingOutcome> bindings = bindings(registry, body, inspection, known);
        var availability = new TechniqueSelector.Availability(bindings, bindings.keySet(), progress.getCooldownsMap());
        double distance = player.distanceTo(target);
        Optional<TechniqueReference> chosen = TechniqueSelector.choose(
                context(player, target, registry, body, progress, availability, distance), known, new Random(seed));
        if (chosen.isPresent()) {
            return new Chosen(chosen.get());
        }
        if (progress.hasActiveCast()) {
            return new Busy();
        }
        if (known.stream().noneMatch(entry -> attack(registry, entry))) {
            return new Unlearned();
        }
        for (double nearer = distance - REACH_PROBE_STEP; nearer >= 0; nearer -= REACH_PROBE_STEP) {
            // 同一份身体、冷却和持物，只把目标挪近：挪近就能出，说明差的只是距离。
            var probe = context(player, target, registry, body, progress, availability, nearer);
            if (TechniqueSelector.choose(probe, known, new Random(seed)).isPresent()) {
                return new OutOfReach();
            }
        }
        return new Nothing();
    }

    private static TechniqueSelector.Context context(ServerPlayer player, LivingEntity target,
                                                     TechniqueRegistry registry, BodySnapshot body,
                                                     TechniqueProgress progress,
                                                     TechniqueSelector.Availability availability, double distance) {
        // 选式情境：距离单独给，好试「再近一些」。
        var situation = new TechniqueSelector.Situation(body.settledAt().elapsedMillis(), Math.min(1, body.partHpRatio()),
                qiRatio(body), distance, TechniqueSelector.TargetState.ENGAGED,
                legForceNewtons(body), TechniqueWeaponLengths.of(player.getMainHandItem()));
        // 对手此刻身上的东西：和生物挑式同一个算法，接续成立的式分数高（腿伤了偏向吃腿伤的式）。
        var combat = new TechniqueSelector.CombatContext(Set.of(), progress,
                Optional.of(target(player, target, distance)), Optional.of(TechniqueExploitScope.read(target)));
        return new TechniqueSelector.Context(registry, situation, availability, combat);
    }

    private static boolean attack(TechniqueRegistry registry, KnownTechnique entry) {
        // 攻击类的式：守、走、养、修炼类都不算「能打的」。
        return registry.find(entry.getTechnique()).map(definition -> definition.getCategory() == Category.ATTACK)
                .orElse(false);
    }

    private static List<KnownTechnique> known(TechniqueRegistry registry, BodySnapshot body,
                                              TechniqueProgress progress) {
        // 已学记录带熟练度，天生式没有学习记录时补一条只有身份的。
        Map<TechniqueReference, KnownTechnique> recorded = new HashMap<>();
        progress.getKnownList().forEach(entry -> recorded.put(entry.getTechnique(), entry));
        var result = new ArrayList<KnownTechnique>();
        for (TechniqueReference reference : TechniqueKnowledge.references(registry, body)) {
            KnownTechnique entry = recorded.get(reference);
            if (entry == null) {
                entry = KnownTechnique.newBuilder().setTechnique(reference).build();
            }
            result.add(entry);
        }
        return result;
    }

    private static Map<TechniqueReference, BindingOutcome> bindings(TechniqueRegistry registry, BodySnapshot body,
                                                                   TechniqueHost.Inspection inspection,
                                                                   List<KnownTechnique> known) {
        // 修炼类不进；有持物规则时只认当前双手；绑得上、付得起、做得了功的才进候选。
        var heldItems = inspection.heldItems();
        var result = new HashMap<TechniqueReference, BindingOutcome>();
        for (KnownTechnique entry : known) {
            TechniqueReference reference = entry.getTechnique();
            Optional<TechniqueDefinition> found = registry.find(reference);
            if (found.isEmpty() || found.get().getCategory() == Category.CULTIVATION) {
                continue;
            }
            TechniqueDefinition definition = found.get();
            var rules = registry.bookOf(reference).filter(book -> book.hasHeldItemRules())
                    .map(book -> book.getHeldItemRules());
            var hand = rules.flatMap(held -> TechniqueHeldItems.find(held, heldItems, definition));
            if (rules.isPresent() && hand.isEmpty()) {
                continue;
            }
            BindingOutcome binding = TechniqueBinder.bind(body, definition, hand.orElse(Hand.HAND_UNSPECIFIED),
                    heldItems.getMainHandSide());
            if (binding.hasBinding() && payable(registry, body, definition, binding.getBinding())) {
                result.put(reference, binding);
            }
        }
        return result;
    }

    private static boolean payable(TechniqueRegistry registry, BodySnapshot body, TechniqueDefinition definition,
                                   TechniqueBinding binding) {
        // 和生物选式同一份身体预检：真元（含附属付费方）付得起，组织和器官也做得了这一式的功。
        return TechniqueAvailability.affordable(body, definition, binding, registry.addonCostPayers())
                && TechniqueAvailability.workable(body, definition, binding);
    }

    static double qiRatio(BodySnapshot body) {
        // 经脉腔里的真元占容积的比例；外壁的真元不能付功法费用，不算。
        double capacity = body.structure().lumenVolume();
        if (capacity == 0) {
            return 0;
        }
        double occupied = body.meridianStates().stream().mapToDouble(state -> state.lumenQi().volume()).sum();
        return Math.min(1, occupied / capacity);
    }

    static double legForceNewtons(BodySnapshot body) {
        // 腿部肌肉只扣疲劳和功法曲线、不扣伤势的力量合计，和生物选式同一口径：
        // 出腿门槛防的是腿累了还踢，伤腿歇不回来，不能让受了伤的人一直出不了腿。
        return body.structure().tissues().stream()
                .filter(SelectorReadout::legMuscle)
                .mapToDouble(tissue -> unhurtStrengthNewtons(body, tissue))
                .sum();
    }

    private static double unhurtStrengthNewtons(BodySnapshot body, Anatomy.TissueDefinition tissue) {
        // 有效力量里伤势是乘上去的完好率，除回去；这块肌肉或所在部位已毁的不算。
        double health = healthRatio(body, tissue);
        if (health <= 0) {
            return 0;
        }
        return TissueCapabilities.available(body, tissue.id()).strengthNewtons() / health;
    }

    private static double healthRatio(BodySnapshot body, Anatomy.TissueDefinition tissue) {
        // 这块组织和它所在部位的完好率取低的，不超过 1。
        double tissueRatio = body.tissueStates().stream()
                .filter(state -> state.id().equals(tissue.id()))
                .mapToDouble(state -> state.hp() / tissue.maxHp())
                .findFirst()
                .orElse(0);
        double partMaximum = body.structure().parts().stream()
                .filter(part -> part.id().equals(tissue.partId()))
                .mapToDouble(Anatomy.PartDefinition::maxHp)
                .findFirst()
                .orElseThrow();
        double partRatio = body.partStates().stream()
                .filter(part -> part.id().equals(tissue.partId()))
                .mapToDouble(part -> part.hp() / partMaximum)
                .findFirst()
                .orElse(0);
        return Math.min(1, Math.min(tissueRatio, partRatio));
    }

    private static boolean legMuscle(Anatomy.TissueDefinition tissue) {
        // 按组织标签认腿部肌肉。
        return tissue.tags().stream().anyMatch(tag -> tag.value().equals(LEG_MUSCLE));
    }

    private static TechniqueSelector.TargetContext target(ServerPlayer player, LivingEntity target, double distance) {
        // 远程候选用给定距离、真实视线和弹药；速度和接近与否按两边的运动算。
        TargetDistanceBand band = TargetDistanceBand.FAR;
        if (distance < NEAR_DISTANCE) {
            band = TargetDistanceBand.NEAR;
        } else if (distance <= MEDIUM_DISTANCE) {
            band = TargetDistanceBand.MEDIUM;
        }
        var visibility = TechniqueSelector.Visibility.HIDDEN;
        if (player.hasLineOfSight(target)) {
            visibility = TechniqueSelector.Visibility.VISIBLE;
        }
        var ammunition = TechniqueSelector.Ammunition.UNAVAILABLE;
        if (!player.getProjectile(player.getMainHandItem()).isEmpty()) {
            ammunition = TechniqueSelector.Ammunition.AVAILABLE;
        }
        var approach = TechniqueSelector.Approach.NOT_APPROACHING;
        var offset = target.position().subtract(player.position());
        var targetMovement = target.getDeltaMovement();
        if (offset.dot(targetMovement.subtract(player.getDeltaMovement())) < 0) {
            approach = TechniqueSelector.Approach.APPROACHING;
        }
        double speed = targetMovement.horizontalDistance() * TICKS_PER_SECOND;
        return new TechniqueSelector.TargetContext(band, visibility, speed, approach, ammunition, Set.of());
    }
}
