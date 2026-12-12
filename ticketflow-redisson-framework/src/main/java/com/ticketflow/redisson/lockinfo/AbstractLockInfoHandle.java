package com.ticketflow.redisson.lockinfo;


import com.ticketflow.core.SpringUtil;
import com.ticketflow.redisson.parser.ExtParameterNameDiscoverer;
import com.ticketflow.util.StringUtil;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.TypedValue;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.util.ObjectUtils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static com.ticketflow.redisson.core.Constants.SEPARATOR;

/**
 * 锁名构造器的抽象基类。
 * <p>
 * 最终生成的 Redis 锁 key 格式：
 * {prefixDistinctionName}-{getLockPrefixName()}:{name}:{key 值}
 * 示例：default-SERVICE_LOCK:PROGRAM_ORDER_CREATE_V2:123
 * <p>
 * getLockName()      — 从 @ServiceLock/@RepeatExecuteLimit 注解 + SpEL 动态构建（给切面用）
 * buildLockName() — 直接拼接字符串（给 ServiceLockTool 手动调用用）
 * <p>
 * 两个入口统一使用 getLockPrefixName() 前缀，保证同一业务名（name+key）
 * 在注解入口与编程式入口（ServiceLockTool）下生成相同的锁名，跨入口互斥生效。
 * <p>
 * SpEL 解析（getSpElKey）：将注解中的 "#programId" 等表达式，根据方法参数名和入参值求值。
 * 使用 ExtParameterNameDiscoverer 获取参数名（兼容 Java 8 -parameters 和无 -parameters 编译）。
 * <p>
 * 两个子类通过 getLockPrefixName() 使用不同的前缀，防止锁名冲突：
 * ServiceLockHandle              → "SERVICE_LOCK"
 * RepeatExecuteLimitLockInfoHandle → "REPEAT_EXECUTE_LIMIT"
 **/
@Slf4j
public abstract class AbstractLockInfoHandle implements LockInfoHandle {

    private final ParameterNameDiscoverer nameDiscoverer = new ExtParameterNameDiscoverer();

    private final ExpressionParser parser = new SpelExpressionParser();

    /**
     * 锁信息前缀
     *
     * @return 具体前缀
     *
     */
    protected abstract String getLockPrefixName();

    @Override
    public String getLockName(JoinPoint joinPoint, String name, String[] keys) {
        return SpringUtil.getPrefixDistinctionName()          // ① 环境前缀，如 "default"
                + "-" + getLockPrefixName()                    // ② 锁类型前缀，如 "SERVICE_LOCK"
                + SEPARATOR + name                             // ③ 业务名，如 "UPDATE_ORDER_STATUS_LOCK"
                + getRelKey(joinPoint, keys);                  // ④ SpEL 求值结果，如 ":123456"
    }

    @Override
    public String buildLockName(String name, String[] keys) {
        List<String> definitionKeyList = new ArrayList<>();
        for (String key : keys) {
            if (StringUtil.isNotEmpty(key)) {
                definitionKeyList.add(key);
            }
        }
        return SpringUtil.getPrefixDistinctionName() + "-" +
                getLockPrefixName() + SEPARATOR + name + SEPARATOR + String.join(SEPARATOR, definitionKeyList);
    }

    /**
     * 获取自定义键
     *
     */
    private String getRelKey(JoinPoint joinPoint, String[] keys) {
        Method method = getMethod(joinPoint);
        List<String> definitionKeys = getSpElKey(keys, method, joinPoint.getArgs());
        return SEPARATOR + String.join(SEPARATOR, definitionKeys);
    }

    private Method getMethod(JoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        if (method.getDeclaringClass().isInterface()) {
            try {
                method = joinPoint.getTarget().getClass().getDeclaredMethod(signature.getName(),
                        method.getParameterTypes());
            } catch (Exception e) {
                log.error("get method error ", e);
            }
        }
        return method;
    }

    /*
    * #orderCancelDto.orderNumber 的意思是"取第一个参数 orderCancelDto 的 orderNumber 属性"。
    * MethodBasedEvaluationContext 提供了"参数名 → 参数值"的映射，Spring 的 SpelExpressionParser 负责解析表达式
    */
    /**
     * 解析注解上的 SpEL 键。
     * <p>
     * 解析失败必须包成可定位的业务异常：注解里写错一个 {@code #dto.xxx}，以前会直接抛
     * SpelEvaluationException 到调用方（该接口 100% 500），而日志里只有 SpEL 的原始栈，
     * 不含注解所在的类和方法 —— 等于知道"表达式错了"却不知道"哪一处错了"。
     */
    private List<String> getSpElKey(String[] definitionKeys, Method method, Object[] parameterValues) {
        List<String> definitionKeyList = new ArrayList<>();
        EvaluationContext context = new MethodBasedEvaluationContext(
                TypedValue.NULL, method, parameterValues, nameDiscoverer);
        for (String definitionKey : definitionKeys) {
            if (ObjectUtils.isEmpty(definitionKey)) {
                continue;
            }
            try {
                Object objKey = parser.parseExpression(definitionKey).getValue(context);
                definitionKeyList.add(ObjectUtils.nullSafeToString(objKey));
            } catch (Exception e) {
                throw new IllegalStateException("锁注解 SpEL 解析失败: "
                        + method.getDeclaringClass().getSimpleName() + "#" + method.getName()
                        + " key=" + definitionKey, e);
            }
        }
        return definitionKeyList;
    }

}