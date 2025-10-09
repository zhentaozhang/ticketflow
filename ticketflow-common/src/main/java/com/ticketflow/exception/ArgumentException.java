package com.ticketflow.exception;

import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 参数校验异常。
 * 携带 code（错误码）和 argumentErrorList（格式 [{argumentName, message}]），
 * 用于批量参数校验场景（如 Hibernate Validator 拦截后的结构化错误）
 */

@Data
@EqualsAndHashCode(callSuper = false)
public class ArgumentException extends BaseException {

	private Integer code;
	
	private List<ArgumentError> argumentErrorList;
	
	public ArgumentException(Integer code, List<ArgumentError> argumentErrorList) {
		this.code = code;
		// 拷贝一份：调用方传进来的 List 之后还会被复用（网关里是同一个 ArrayList 反复 add 后抛出），
		// 不拷贝会让异常对象的内容在抛出后继续变化，日志与响应体对不上。
		this.argumentErrorList = argumentErrorList == null ? null : new ArrayList<>(argumentErrorList);
	}

	public List<ArgumentError> getArgumentErrorList() {
		// @Data 生成的 getter 会直接暴露内部 List，异常对象可能被序列化到响应体后仍被外部修改
		return argumentErrorList == null ? null : Collections.unmodifiableList(argumentErrorList);
	}

	public ArgumentException(String message) {
		super(message);
	}

	public ArgumentException(Integer code, String message) {
		super(message);
		this.code = code;
	}

	public ArgumentException(Throwable cause) {
		super(cause);
	}

	public ArgumentException(String message, Throwable cause) {
		super(message, cause);
	}

	public ArgumentException(Integer code, String message, Throwable cause) {
		super(message, cause);
		this.code = code;
	}
}
