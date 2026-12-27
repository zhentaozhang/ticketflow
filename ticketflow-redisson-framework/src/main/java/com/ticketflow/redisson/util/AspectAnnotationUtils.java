package com.ticketflow.redisson.util;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;

/**
 * AOP 注解判定工具类。
 * 用于判断连接点目标方法自身是否声明了指定注解（支持类级切面优先让位于方法级切面）。
 */
public final class AspectAnnotationUtils {

    private AspectAnnotationUtils() {
    }

    /**
     * 判断目标方法自身是否声明了指定注解。
     * <p>
     * 先看连接点签名上的方法：JDK 动态代理下它来自接口，注解若只写在实现类上则看不到，
     * 因此再按 {@code target.getClass()} 反射查一次同名同参方法。
     * 实现类没有该方法（桥接/代理生成）时返回 false，由调用方按"方法未标注"处理。
     *
     * @param joinPoint      连接点
     * @param annotationType 目标注解类型
     * @return true 表示目标方法（或其接口方法）声明了该注解
     */
    public static boolean isMethodAnnotated(ProceedingJoinPoint joinPoint, Class<? extends Annotation> annotationType) {
        Method signatureMethod = ((MethodSignature) joinPoint.getSignature()).getMethod();
        if (signatureMethod.isAnnotationPresent(annotationType)) {
            return true;
        }
        Object target = joinPoint.getTarget();
        if (target == null) {
            return false;
        }
        try {
            Method targetMethod = target.getClass()
                    .getMethod(signatureMethod.getName(), signatureMethod.getParameterTypes());
            return targetMethod.isAnnotationPresent(annotationType);
        } catch (NoSuchMethodException e) {
            return false;
        }
    }
}
