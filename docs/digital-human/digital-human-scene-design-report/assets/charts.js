/* 数字人场景建模方案设计报告 · 图表初始化（ECharts + Mermaid） */
(function () {
  'use strict';

  var rootStyle = getComputedStyle(document.documentElement);
  function cssVar(name, fallback) {
    var v = rootStyle.getPropertyValue(name);
    return (v && v.trim()) ? v.trim() : fallback;
  }

  var C = {
    ink: cssVar('--ink', '#1f2328'),
    muted: cssVar('--muted', '#5b6570'),
    rule: cssVar('--rule', '#e3e7ec'),
    accent: cssVar('--accent', '#0f766e'),
    accent2: cssVar('--accent2', '#b45309'),
    bg2: cssVar('--bg2', '#ffffff'),
    danger: '#b91c1c'
  };

  var FONT = "'WorkSans','Microsoft YaHei','PingFang SC',sans-serif";
  var charts = [];

  function initChart(id, option) {
    var el = document.getElementById(id);
    if (!el || typeof echarts === 'undefined') return;
    var chart = echarts.init(el, null, { renderer: 'svg' });
    chart.setOption(option);
    charts.push(chart);
  }

  function baseGrid() {
    return { left: 48, right: 28, top: 36, bottom: 44, containLabel: true };
  }

  function tooltip(extra) {
    var t = {
      trigger: 'item',
      backgroundColor: C.bg2,
      borderColor: C.rule,
      textStyle: { color: C.ink, fontFamily: FONT, fontSize: 12 }
    };
    if (extra) { for (var k in extra) { t[k] = extra[k]; } }
    return t;
  }

  /* 图 1　能力域成熟度（水平条形） */
  initChart('chart-maturity', {
    animation: false,
    grid: baseGrid(),
    tooltip: tooltip({ trigger: 'axis', axisPointer: { type: 'shadow' } }),
    xAxis: {
      type: 'value', max: 100,
      axisLabel: { color: C.muted, fontFamily: FONT },
      splitLine: { lineStyle: { color: C.rule } }
    },
    yAxis: {
      type: 'category',
      data: ['场景封装', '统一状态源', 'GLB 资产加载', '程序化 3D 渲染', '口型同步', '2D 兜底'],
      axisLabel: { color: C.ink, fontFamily: FONT },
      axisLine: { lineStyle: { color: C.rule } },
      axisTick: { show: false }
    },
    series: [{
      type: 'bar',
      barWidth: 18,
      data: [
        { value: 10, itemStyle: { color: C.danger } },
        { value: 15, itemStyle: { color: C.danger } },
        { value: 45, itemStyle: { color: C.accent2 } },
        { value: 70, itemStyle: { color: C.accent } },
        { value: 75, itemStyle: { color: C.accent } },
        { value: 85, itemStyle: { color: C.accent } }
      ],
      label: { show: true, position: 'right', color: C.muted, fontFamily: FONT, fontSize: 11 },
      itemStyle: { borderRadius: [0, 4, 4, 0] }
    }]
  });

  /* 图 2　优先级分布（饼图） */
  initChart('chart-priority', {
    animation: false,
    tooltip: tooltip(),
    legend: {
      bottom: 0, icon: 'circle',
      textStyle: { color: C.ink, fontFamily: FONT }
    },
    series: [{
      type: 'pie',
      radius: ['42%', '68%'],
      center: ['50%', '46%'],
      avoidLabelOverlap: true,
      label: {
        show: true,
        formatter: '{b}\n{c} 项',
        color: C.ink,
        fontFamily: FONT,
        fontSize: 12
      },
      data: [
        { name: 'P0 最高优先', value: 3, itemStyle: { color: C.accent2 } },
        { name: 'P1 高优先', value: 3, itemStyle: { color: C.accent } },
        { name: 'P2 中优先', value: 2, itemStyle: { color: C.muted } }
      ]
    }]
  });

  /* 图 6　V09 非法 JSON 返回码（修复前 vs 修复后） */
  initChart('chart-v09-http', {
    animation: false,
    grid: baseGrid(),
    tooltip: tooltip({ trigger: 'axis', axisPointer: { type: 'shadow' } }),
    xAxis: {
      type: 'category',
      data: ['修复前', '修复后'],
      axisLabel: { color: C.ink, fontFamily: FONT },
      axisLine: { lineStyle: { color: C.rule } },
      axisTick: { show: false }
    },
    yAxis: {
      type: 'value', max: 400,
      name: 'HTTP 状态码',
      nameTextStyle: { color: C.muted, fontFamily: FONT },
      axisLabel: { color: C.muted, fontFamily: FONT },
      splitLine: { lineStyle: { color: C.rule } }
    },
    series: [{
      type: 'bar',
      barWidth: 72,
      data: [
        { value: 200, itemStyle: { color: C.danger } },
        { value: 400, itemStyle: { color: C.accent } }
      ],
      label: {
        show: true, position: 'top',
        formatter: function (p) { return String(p.value); },
        color: C.ink, fontFamily: FONT, fontWeight: 'bold'
      },
      itemStyle: { borderRadius: [6, 6, 0, 0] }
    }]
  });

  /* 图 7　V09 部署校验结果（PASS / FAIL） */
  initChart('chart-v09-result', {
    animation: false,
    tooltip: tooltip(),
    legend: {
      bottom: 0, icon: 'circle',
      textStyle: { color: C.ink, fontFamily: FONT }
    },
    series: [{
      type: 'pie',
      radius: ['42%', '68%'],
      center: ['50%', '46%'],
      label: {
        show: true,
        formatter: '{b}\n{c} 项',
        color: C.ink,
        fontFamily: FONT,
        fontSize: 12
      },
      data: [
        { name: 'PASS', value: 46, itemStyle: { color: C.accent } },
        { name: 'FAIL', value: 0, itemStyle: { color: C.danger } }
      ]
    }]
  });

  /* 结构图：Mermaid */
  if (typeof mermaid !== 'undefined') {
    mermaid.initialize({
      startOnLoad: true,
      theme: 'neutral',
      securityLevel: 'loose',
      themeVariables: {
        fontFamily: FONT,
        primaryColor: C.bg2,
        primaryBorderColor: C.accent,
        primaryTextColor: C.ink,
        lineColor: C.muted,
        secondaryColor: '#f1f5f4',
        tertiaryColor: '#f1f5f4'
      }
    });
  }

  /* 自适应 */
  var raf = null;
  window.addEventListener('resize', function () {
    if (raf) cancelAnimationFrame(raf);
    raf = requestAnimationFrame(function () {
      charts.forEach(function (c) { c.resize(); });
    });
  });
})();
