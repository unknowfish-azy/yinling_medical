package com.example.ylysh.eda;

/**
 * 规划器：把一句自然语言变成有序步骤。
 * <p>
 * 实现必须自我约束——不认识的工具不产出、超出步数上限直接截断，
 * 让"计划"永远是运行时可执行的，而不是一段好看的文字。
 */
public interface EdaPlanner {

    EdaPlan plan(String question, EdaBudget budget, EdaRunConfig config);
}
