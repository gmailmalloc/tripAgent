package trip.domain.conversation;

import trip.BizException;
import trip.domain.memory.*;
import trip.domain.shared.Text;
import java.util.*;

/**
 * 只接受有用户原文依据的偏好。整批校验成功后才返回新快照。
 */
public final class PreferenceService {
    private PreferenceService() {}

    /**
     * 在副本上按顺序应用一批偏好操作，逐条核对来源和修改权限。
     * 只有事实确实变化时才推进整份快照的版本，任一校验失败都不会改写原快照。
     */
    public static MemorySnapshot apply(MemorySnapshot base, MemoryPatch patch,
                                       Map<Integer,String> sources, boolean historical) {
        List<MemoryFact> facts = new ArrayList<>(base.getFacts());
        for (MemoryOperation op : patch.getOperations()) {
            int source = evidenceSource(op, sources);
            validateOperation(op);
            applyOperation(facts, op, source, historical);
        }
        return facts.equals(base.getFacts()) ? base : new MemorySnapshot(base.getVersion() + 1, facts);
    }

    /**
     * 检查证据是否出自指定用户消息。只有一个来源时允许省略编号，多条原文必须明确来源。
     */
    private static int evidenceSource(MemoryOperation op, Map<Integer,String> sources) {
        Integer source = op.getSource();
        if (source == null && sources.size() == 1) source = sources.keySet().iterator().next();
        if (source == null || !sources.containsKey(source) || Text.isBlank(op.getEvidence())
                || !sources.get(source).contains(op.getEvidence()))
            throw new BizException("偏好证据必须来自指定的用户原文。");
        return source;
    }

    /**
     * 新增需要主体、主题和值，修改需要新值，撤回可省略值。
     */
    private static void validateOperation(MemoryOperation op) {
        if (op.getOp() == null || op.getOp() != MemoryOperation.Action.DELETE && Text.isBlank(op.getValue()))
            throw new BizException("缺少偏好操作或偏好值。");
        if (op.getOp() == MemoryOperation.Action.ADD
                && (Text.isBlank(op.getSubject()) || Text.isBlank(op.getKey()) || op.getTargetId() != null))
            throw new BizException("新增偏好需要主体和主题，不能指定编号。");
    }

    /**
     * 先定位已有事实，再处理迟到的历史提取和重复新增。更新或撤回必须命中有效版本。
     */
    private static void applyOperation(List<MemoryFact> facts, MemoryOperation op, int source, boolean historical) {
        boolean add = op.getOp() == MemoryOperation.Action.ADD;
        int index = indexOfFact(facts, op, add);
        MemoryFact prior = index < 0 ? null : facts.get(index);
        /*
         * 历史摘要不能覆盖更晚的更新或删除，先按消息编号去重，再检查版本。
         */
        if (prior != null && historical && source <= prior.getSource()) return;
        if (add) {
            if (alreadyRecorded(prior, op)) return;
        } else {
            requireCurrentVersion(prior, op);
        }

        MemoryFact next = nextFact(prior, op, source);
        if (index < 0) facts.add(next);
        else facts.set(index, next);
    }

    /**
     * 新增时按主体和主题查重，更新和撤回时按事实编号定位。
     */
    private static int indexOfFact(List<MemoryFact> facts, MemoryOperation op, boolean add) {
        for (int i = 0; i < facts.size(); i++) {
            MemoryFact fact = facts.get(i);
            boolean matches = add
                    ? fact.getSubject().equals(op.getSubject()) && fact.getKey().equals(op.getKey())
                    : fact.getId().equals(op.getTargetId());
            if (matches) return i;
        }
        return -1;
    }

    /**
     * 只接受针对当前有效版本的修改，防止模型按旧上下文覆盖后来更新的偏好。
     */
    private static void requireCurrentVersion(MemoryFact prior, MemoryOperation op) {
        if (prior == null || !prior.isActive() || !Objects.equals(op.getExpectedVersion(), prior.getVersion()))
            throw new BizException("偏好不存在或版本已变更。");
    }

    /**
     * 相同偏好重复新增时保持不变，值发生变化则要求显式提交更新。
     */
    private static boolean alreadyRecorded(MemoryFact prior, MemoryOperation op) {
        if (prior == null || !prior.isActive()) return false;
        if (prior.getValue().equals(op.getValue())) return true;
        throw new BizException("已有同名偏好，请使用 UPDATE 并提供当前版本。");
    }

    /**
     * 新事实分配编号，已有事实沿用编号并推进版本。撤回时保留原值和本次证据并标记为失效。
     */
    private static MemoryFact nextFact(MemoryFact prior, MemoryOperation op, int source) {
        boolean active = op.getOp() != MemoryOperation.Action.DELETE;
        return new MemoryFact(prior == null ? UUID.randomUUID().toString() : prior.getId(),
                prior == null ? 1 : prior.getVersion() + 1, prior == null ? op.getSubject() : prior.getSubject(),
                prior == null ? op.getKey() : prior.getKey(), active ? op.getValue() : prior.getValue(),
                op.getEvidence(), source, active);
    }
}
