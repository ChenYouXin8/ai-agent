package io.github.chenyouxin8.chenaiagent.task;

/**
 * 步骤闸门策略：在调度轮次之间调整「尚未执行的审批闸门」。
 *
 * <p>存在的理由：`ApprovalStatus.PENDING` 是静态的——任务建好时挂上闸门，就一定会停一次等人点。
 * 但真实业务里「要不要人看」往往取决于上一步的结果：质检的裂纹必须人审，空检出就不必。
 * 把这个判断放在策略里，核心运行时不需要知道任何业务规则。
 *
 * <p>约定：实现必须只读任务的步骤与输出，不做网络调用、不阻塞；返回后由运行时继续调度。
 * 允许的动作只有两种——保持 PENDING（等人），或把闸门标记为已放行并跳过该步骤。
 */
public interface StepGatePolicy {

    /** 在每一轮调度前调用；实现应自行判断是否与当前任务相关，无关时直接返回。 */
    void adjust(ChenTask task);
}
