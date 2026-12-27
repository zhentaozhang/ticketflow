package com.ticketflow.util;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 字符串工具类。
 * isNotEmpty 比常见工具类更严格——额外排除 "null"/"undefined"/"NULL" 字符串
 */
public class StringUtil {

	/**
	 * 判断字符串不为空
	 * @param str 字符串
	 * @return boolean
	 */
	public static boolean isNotEmpty(String str) {
		return (str != null && !str.isEmpty() && !str.trim().isEmpty() && !"null".equalsIgnoreCase(str.trim())
				&& !"undefined".equalsIgnoreCase(str.trim()) && !"NULL".equalsIgnoreCase(str.trim()));
	}

	/**
	 * 判断字符串为空
	 * @param str 字符串
	 * @return boolean
	 */
	public static boolean isEmpty(String str) {
		return !StringUtil.isNotEmpty(str);
	}

	/**
	 * 将流转换为字符串（使用 JDK 9+ readAllBytes 高效缓冲读取）
	 *
	 * @param is 输入流，为 null 时返回 null
	 * @return 字符串
	 * @throws RuntimeException 读取流失败（包装 IOException）
	 */
	public static String inputStreamConvertString(InputStream is) {
		if (is == null) {
			return null;
		}
		try {
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new RuntimeException("流转换为字符串失败！", e);
		}
	}

	/**
	 * 将URL参数转成map（用于支付宝回调 form-urlencoded 解析）
	 */
	public static Map<String, String> convertQueryStringToMap(String queryString) {
		Map<String, String> resultMap = new HashMap<>(32);
		if (isEmpty(queryString)) {
			return resultMap;
		}
		String[] params = queryString.split("&");
		for (String param : params) {
			String[] keyValue = param.split("=", 2);
			if (keyValue.length == 2) {
				String key = URLDecoder.decode(keyValue[0], StandardCharsets.UTF_8);
				String value = URLDecoder.decode(keyValue[1], StandardCharsets.UTF_8);
				resultMap.put(key, value);
			}
		}
		return resultMap;
	}
}
