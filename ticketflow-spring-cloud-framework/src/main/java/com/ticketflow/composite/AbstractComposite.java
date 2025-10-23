package com.ticketflow.composite;

/**
 * 组合模式节点抽象——同一 type 的节点按 tier、order 线性执行。
 * <p>
 * type()         → 属于哪条校验链（与 CompositeCheckType 枚举对应）
 * executeTier()  → 阶段（数字越小越靠前执行）
 * executeOrder() → 同一阶段内的执行顺序
 * <p>
 * 4 条校验链都只有 2~3 个节点，不再构建树，由 CompositeContainer 排序后顺序执行。
 **/
public abstract class AbstractComposite<T> {

    /**
     * 执行具体业务的抽象方法，由子类具体实现。
     *
     * @param param 泛型参数，用于业务执行。
     */
    protected abstract void execute(T param);

    /**
     * 获取返回组件的类型
     *
     * @return 返回组件的类型。
     */
    public abstract String type();

    /**
     * 返回组件的执行阶段
     *
     * @return 返回组件的执行阶段
     */
    public abstract Integer executeTier();

    /**
     * 返回组件在同一阶段中的执行顺序
     *
     * @return 返回组件在同一阶段中的执行顺序
     */
    public abstract Integer executeOrder();
}