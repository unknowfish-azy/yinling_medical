#!/usr/bin/env python3
"""知识库导入流水线：校验、去重、合规检查、按现有 Markdown 格式入库。

仅使用标准库；不抓取全文、不复制受版权保护的原文，条目为公开指南的摘要。
"""
from __future__ import annotations

import hashlib
import json
import re
from datetime import date, datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
KNOWLEDGE = ROOT / "src" / "main" / "resources" / "knowledge" / "care-knowledge.md"
MANIFEST = ROOT / "docs" / "knowledge-import-manifest-2026-12-05.json"
TODAY = date(2026, 12, 5)
MAX_AGE_DAYS = 730

ALLOWED_CATEGORIES = {
    "用药基础", "慢病用药", "监测", "安全急救", "饮食生活",
    "照护沟通", "康复训练", "辅具适配", "感染防控", "管道护理", "心理支持",
}

FORBIDDEN = ["根治", "包治", "保证治愈", "神药", "替代医生", "不用就医", "绝对安全"]
# 不写入具体剂量；出现 mg/片/粒/毫升 等剂量单位时拒绝入库
DOSE_PATTERN = re.compile(r"\d+\s*(mg|毫克|g|克|片|粒|毫升|ml|IU|单位)", re.IGNORECASE)

ENTRIES = [
    {
        "title": "华法林与维生素K饮食",
        "category": "慢病用药",
        "source": "《华法林抗凝治疗的中国专家共识》及华法林钠片说明书",
        "issuer": "中华医学会心血管病学分会",
        "reviewed": "2026-12-05",
        "tags": ["华法林", "维生素K", "绿叶菜", "饮食", "INR"],
        "content": "华法林靠抑制维生素K依赖凝血因子起效，突然大量增加或减少菠菜、油菜、西兰花等绿叶菜，或大量喝绿茶，会让INR波动。关键是保持饮食稳定，不要一次性吃一大盘；新增保健品、中药前先问医生。出现牙龈出血、黑便、皮下大片瘀斑及时就医并查INR。",
    },
    {
        "title": "二甲双胍与肾功能和造影剂",
        "category": "慢病用药",
        "source": "《中国2型糖尿病防治指南》及盐酸二甲双胍片说明书",
        "issuer": "中华医学会糖尿病学分会",
        "reviewed": "2026-12-05",
        "tags": ["二甲双胍", "肾功能", "eGFR", "造影剂", "乳酸酸中毒"],
        "content": "二甲双胍主要经肾排泄，肾功能下降时需由医生评估是否减量或停用。做含碘造影检查前后要主动告知医生正在服用二甲双胍，按医嘱暂停并复查肾功能。出现持续呕吐、腹泻、乏力、呼吸深快或意识改变，要警惕乳酸酸中毒，立即就医。",
    },
    {
        "title": "利尿剂与低钾低钠",
        "category": "慢病用药",
        "source": "《中国心力衰竭诊断和治疗指南》及呋塞米片说明书",
        "issuer": "中华医学会心血管病学分会",
        "reviewed": "2026-12-05",
        "tags": ["利尿剂", "呋塞米", "低钾", "低钠", "电解质"],
        "content": "呋塞米等利尿剂会增加尿量，也可能带走钾、钠。老人出现乏力、心慌、腿抽筋、意识淡漠或血压偏低，要尽快查电解质。不要自行加量或补钾，补钾方案需医生根据血钾决定；记录每天尿量和体重，复诊时带给医生。",
    },
    {
        "title": "他汀相关肌肉症状",
        "category": "慢病用药",
        "source": "《中国成人血脂异常防治指南》及他汀类药品说明书",
        "issuer": "中华医学会心血管病学分会",
        "reviewed": "2026-12-05",
        "tags": ["他汀", "肌肉疼痛", "肌酸激酶", "横纹肌溶解"],
        "content": "他汀可能引起肌肉酸痛、乏力，多数较轻，但极少数会发展为横纹肌溶解。出现双侧大腿或肩背明显疼痛、无力、酱油色尿，应立即停药并就医，查肌酸激酶和肾功能。不要因为担心副作用自行停用他汀，先让医生评估换药或调整。",
    },
    {
        "title": "左甲状腺素与钙铁间隔",
        "category": "慢病用药",
        "source": "左甲状腺素钠片说明书及《成人甲状腺功能减退症诊治指南》",
        "issuer": "中华医学会内分泌学分会",
        "reviewed": "2026-12-05",
        "tags": ["左甲状腺素", "优甲乐", "钙片", "铁剂", "间隔"],
        "content": "左甲状腺素建议早晨空腹、固定时间服用，与钙片、铁剂、铝碳酸镁等间隔至少4小时，与豆制品、浓咖啡也尽量错开。漏服后不要一次补两倍。调整剂量后按医嘱复查TSH，不要凭感觉自行加量。",
    },
    {
        "title": "阿仑膦酸钠怎么吃",
        "category": "慢病用药",
        "source": "阿仑膦酸钠片说明书及《原发性骨质疏松症诊疗指南》",
        "issuer": "中华医学会骨质疏松和骨矿盐疾病分会",
        "reviewed": "2026-12-05",
        "tags": ["阿仑膦酸钠", "骨质疏松", "空腹", "直立", "食管"],
        "content": "阿仑膦酸钠需清晨空腹用足量白水送服，服后至少30分钟保持直立，不要躺下，也不要同时喝牛奶、咖啡或吃钙片。吞咽困难、食管疾病或不能直立者不适合自行使用。出现胸骨后疼痛、吞咽疼痛要停药就医。",
    },
    {
        "title": "地高辛中毒要早识别",
        "category": "慢病用药",
        "source": "地高辛片说明书及《心力衰竭合理用药指南》",
        "issuer": "国家药品监督管理局",
        "reviewed": "2026-12-05",
        "tags": ["地高辛", "中毒", "恶心", "黄绿视", "心率慢"],
        "content": "地高辛治疗窗窄，老人肾功能下降时更容易蓄积。出现恶心呕吐、食欲差、看东西发黄或发绿、心慌、脉搏明显变慢或乱，要警惕中毒，尽快就医查地高辛浓度和电解质。不要自行加量，也不要与自行购买的中药、保健品混用。",
    },
    {
        "title": "抗血小板药与胃出血",
        "category": "慢病用药",
        "source": "《阿司匹林抗血小板治疗专家共识》及药品说明书",
        "issuer": "中华医学会心血管病学分会",
        "reviewed": "2026-12-05",
        "tags": ["阿司匹林", "氯吡格雷", "胃出血", "黑便", "抗血小板"],
        "content": "阿司匹林、氯吡格雷等抗血小板药会增加消化道出血风险。出现黑便、呕咖啡色物、头晕乏力、面色苍白，要立即就医。不要自行停药或加用止痛药；需要做胃肠镜、拔牙或手术前，先让医生评估是否暂停。",
    },
    {
        "title": "降压药不能自行停",
        "category": "慢病用药",
        "source": "《中国高血压防治指南》",
        "issuer": "中国高血压联盟",
        "reviewed": "2026-12-05",
        "tags": ["降压药", "停药", "反跳", "血压"],
        "content": "降压药通常需要长期规律服用，血压正常往往是药物在起作用，不代表可以停药。自行停药可能导致血压反跳，增加卒中、心梗风险。出现低血压、头晕或需要减量时，由医生根据家庭血压记录调整。",
    },
    {
        "title": "心衰每天称体重",
        "category": "监测",
        "source": "《中国心力衰竭诊断和治疗指南》",
        "issuer": "中华医学会心血管病学分会",
        "reviewed": "2026-12-05",
        "tags": ["心衰", "体重", "水肿", "限水", "每日监测"],
        "content": "心衰老人建议每天晨起排空小便后、早餐前称体重并记录。3天内体重增加2公斤以上，或鞋变紧、脚踝水肿、夜间憋醒，提示可能液体潴留，应尽快联系医生。限水和利尿剂用量按医嘱执行，不要因为口渴自行多喝或擅自加利尿剂。",
    },
    {
        "title": "房颤与卒中风险",
        "category": "慢病用药",
        "source": "《心房颤动诊断和治疗中国指南》",
        "issuer": "中华医学会心电生理和起搏分会",
        "reviewed": "2026-12-05",
        "tags": ["房颤", "卒中", "抗凝", "脉搏", "CHA2DS2-VASc"],
        "content": "房颤时心房收缩紊乱，容易形成血栓，血栓脱落可导致卒中。摸脉搏发现忽快忽慢、强弱不等，应做心电图确认。医生评估卒中风险后可能会开抗凝药，不能因为怕出血自行停用；出现黑便、血尿、摔倒撞头要尽快就医。",
    },
    {
        "title": "晕厥现场怎么处理",
        "category": "安全急救",
        "source": "《晕厥诊断与治疗中国专家共识》",
        "issuer": "中华医学会心血管病学分会",
        "reviewed": "2026-12-05",
        "tags": ["晕厥", "黑蒙", "倒地", "低血糖", "心律"],
        "content": "老人突然眼前发黑、短暂失去意识，先让其平卧、抬高双腿，保持呼吸道通畅，不要急着喂水喂药。清醒后测血压、血糖和脉搏，观察有无胸痛、心慌、偏瘫、说话不清。首次晕厥、伴胸痛心慌或摔倒受伤，应尽快就医排查心脏和脑血管原因。",
    },
    {
        "title": "脓毒症早期警示",
        "category": "安全急救",
        "source": "WHO脓毒症宣传材料及《中国脓毒症/脓毒性休克急诊治疗指南》",
        "issuer": "世界卫生组织/中国医师协会急诊医师分会",
        "reviewed": "2026-12-05",
        "tags": ["脓毒症", "感染", "发热", "低血压", "意识改变"],
        "content": "感染后出现高热或体温过低、呼吸急促、心慌、血压下降、意识模糊、尿量明显减少，要警惕脓毒症。老人可能不发热，仅表现为突然嗜睡、不愿进食或走路不稳。不要在家观察太久，尽快急诊，明确感染灶并尽早抗感染治疗。",
    },
    {
        "title": "黑便与消化道出血",
        "category": "安全急救",
        "source": "《急性上消化道出血急诊诊治流程专家共识》",
        "issuer": "中国医师协会急诊医师分会",
        "reviewed": "2026-12-05",
        "tags": ["黑便", "呕血", "消化道出血", "贫血", "急诊"],
        "content": "黑便像柏油一样发亮、有腥臭味，或呕出咖啡色物，提示上消化道出血。让老人平卧、禁食禁水，尽快拨打120或送急诊；不要自行吃止血药或止痛药。服用抗凝药、抗血小板药或止痛药者要主动告知医生。",
    },
    {
        "title": "低血糖的15分钟处理",
        "category": "安全急救",
        "source": "《中国2型糖尿病防治指南》低血糖处理章节",
        "issuer": "中华医学会糖尿病学分会",
        "reviewed": "2026-12-05",
        "tags": ["低血糖", "心慌", "出汗", "意识", "补糖"],
        "content": "老人出现心慌、手抖、出汗、饥饿感、说话含糊，先测血糖；无法测时按低血糖处理。清醒者立即进食少量快速吸收的糖，15分钟后复测，未恢复再按医嘱处理。不要给意识不清者强行喂水喂食，以免呛咳，应立即呼叫急救并静脉补糖。",
    },
    {
        "title": "卒中要抢时间",
        "category": "安全急救",
        "source": "《中国急性缺血性脑卒中诊治指南》",
        "issuer": "中华医学会神经病学分会",
        "reviewed": "2026-12-05",
        "tags": ["卒中", "溶栓", "取栓", "时间窗", "120"],
        "content": "突发一侧脸歪、手臂无力、说话不清，立即拨打120，并记下最后正常的时间。缺血性卒中溶栓、取栓都有时间窗，越早到医院越好。不要在家等睡一觉就好，不要自行喂水、喂药或降压，以免呛咳或影响治疗。",
    },
    {
        "title": "胸痛不要自行开车",
        "category": "安全急救",
        "source": "《急性心肌梗死诊断和治疗指南》",
        "issuer": "中华医学会心血管病学分会",
        "reviewed": "2026-12-05",
        "tags": ["胸痛", "心梗", "120", "阿司匹林", "急救"],
        "content": "胸骨后压榨样疼痛、伴大汗、恶心、放射到左肩或下颌，持续不缓解，要立即拨打120，让老人停止活动、半卧位休息。不要自行开车去医院，也不要盲目嚼服阿司匹林——出血、过敏或主动脉夹层时可能有害，是否服用听急救医生指导。",
    },
    {
        "title": "维生素D与防跌倒",
        "category": "饮食生活",
        "source": "《原发性骨质疏松症诊疗指南》及WHO老年人跌倒预防建议",
        "issuer": "中华医学会骨质疏松和骨矿盐疾病分会/世界卫生组织",
        "reviewed": "2026-12-05",
        "tags": ["维生素D", "跌倒", "骨质疏松", "日照", "补充"],
        "content": "维生素D不足会影响肌力和平衡，增加跌倒风险。老人可遵医嘱评估是否需要补充，同时保证适量日照和蛋白质摄入。补充剂量需结合血检和用药，不要自行大剂量长期服用；防跌倒还要配合力量训练、助行器和家居改造。",
    },
    {
        "title": "限盐要看加工食品",
        "category": "饮食生活",
        "source": "《中国居民膳食指南》及《中国高血压防治指南》",
        "issuer": "中国营养学会/中国高血压联盟",
        "reviewed": "2026-12-05",
        "tags": ["限盐", "钠", "加工食品", "高血压", "咸菜"],
        "content": "除了炒菜少放盐，更要留意咸菜、腊肉、火腿、方便面、酱油和外卖中的隐形盐。高血压、心衰、肾病患者按医嘱控盐，但不要过度限盐导致食欲差或电解质紊乱。用葱姜蒜、醋、柠檬等替代部分咸味，逐步减盐更容易坚持。",
    },
    {
        "title": "脱水早期信号",
        "category": "监测",
        "source": "WHO老年人整合照护指南及《中国老年人膳食指南》",
        "issuer": "世界卫生组织/中国营养学会",
        "reviewed": "2026-12-05",
        "tags": ["脱水", "口渴", "尿少", "皮肤", "意识"],
        "content": "老人渴觉减退，脱水不一定口渴。尿量减少、尿色深、口干、皮肤弹性差、头晕、乏力、意识模糊都可能是脱水。发热、腹泻、呕吐或高温天气要主动少量多次补水；心衰、肾病限水者按医嘱，不要一次大量喝水。",
    },
    {
        "title": "谵妄不是老糊涂",
        "category": "照护沟通",
        "source": "《老年患者术后谵妄防治中国专家共识》",
        "issuer": "中华医学会老年医学分会",
        "reviewed": "2026-12-05",
        "tags": ["谵妄", "意识模糊", "幻觉", "感染", "药物"],
        "content": "老人突然注意力不集中、说话混乱、昼夜颠倒、看到不存在的东西，可能是谵妄，而不是单纯的痴呆加重。感染、疼痛、脱水、便秘、缺氧、药物副作用都可能诱发。应尽快就医找原因，家属保持环境安静、有人陪伴、白天开灯夜间关灯，避免约束和频繁搬动。",
    },
    {
        "title": "认知障碍老人怎么沟通",
        "category": "照护沟通",
        "source": "《中国认知障碍患者照料者指南》",
        "issuer": "中国老年医学学会",
        "reviewed": "2026-12-05",
        "tags": ["认知障碍", "沟通", "痴呆", "情绪", "照护"],
        "content": "与认知障碍老人说话要慢、句子短、一次只问一件事，先叫名字再说话，避免反问和指责。老人说错话时不要争辩，先顺着情绪安抚，再引导到安全的事情上。固定作息、熟悉物品和明显标识能减少焦虑；出现突然的行为改变要先排查疼痛、感染和便秘。",
    },
    {
        "title": "糖尿病足怎么护理",
        "category": "饮食生活",
        "source": "《中国糖尿病足防治指南》",
        "issuer": "中华医学会糖尿病学分会",
        "reviewed": "2026-12-05",
        "tags": ["糖尿病足", "足部", "溃疡", "感染", "鞋袜"],
        "content": "每天检查脚底、脚趾缝和鞋内有无异物，洗脚水温用手肘试温，擦干趾缝。不要赤脚走路，不要自行剪鸡眼或修脚，鞋袜要宽松透气。出现破皮、水疱、发黑、红肿热痛或异味，尽快到糖尿病足门诊处理，不要贴创可贴闷住。",
    },
    {
        "title": "尿失禁不是正常衰老",
        "category": "照护沟通",
        "source": "《中国成人尿失禁诊断和治疗指南》",
        "issuer": "中华医学会泌尿外科学分会",
        "reviewed": "2026-12-05",
        "tags": ["尿失禁", "漏尿", "盆底", "护理", "就医"],
        "content": "咳嗽、走路时漏尿，或来不及上厕所，是可以评估和治疗的，不要默默忍受。减少咖啡、浓茶和一次性大量饮水，保持会阴清洁，使用合适吸收用品并及时更换。伴尿痛、血尿、发热或突然尿不出，要尽快就医；盆底训练需在专业指导下进行。",
    },
    {
        "title": "睡眠呼吸暂停要重视",
        "category": "监测",
        "source": "《成人阻塞性睡眠呼吸暂停基层诊疗指南》",
        "issuer": "中华医学会呼吸病学分会",
        "reviewed": "2026-12-05",
        "tags": ["打鼾", "呼吸暂停", "嗜睡", "缺氧", "睡眠"],
        "content": "打鼾声音大、夜间被憋醒、白天嗜睡、晨起头痛，可能提示睡眠呼吸暂停。长期缺氧会增加高血压、房颤和卒中风险。建议做睡眠监测，减重、侧卧、避免睡前饮酒和镇静药可能有帮助；确诊后按医嘱使用呼吸机，不要自行购买偏方。",
    },
    {
        "title": "多重用药请药师复核",
        "category": "慢病用药",
        "source": "《老年人多重用药安全管理专家共识》",
        "issuer": "中华医学会老年医学分会",
        "reviewed": "2026-12-05",
        "tags": ["多重用药", "药师", "处方精简", "相互作用", "Beers"],
        "content": "同时服用5种以上药物，或在不同医院开药，建议每半年请医生或药师做一次完整用药复核。把药名、剂量、频次、开药科室和保健品列成清单，重点排查重复用药、相互作用和跌倒风险。不要自行停药；处方精简应由医生评估后逐步进行。",
    },
    {
        "title": "听力下降与沟通",
        "category": "照护沟通",
        "source": "WHO老年听力损失管理建议",
        "issuer": "世界卫生组织",
        "reviewed": "2026-12-05",
        "tags": ["听力", "耳背", "助听器", "沟通", "认知"],
        "content": "老人听不清会减少交流，增加孤独和认知下降风险。说话时面对面、放慢语速、吐字清楚，不要大喊；环境尽量安静。建议做听力检查，合适时验配助听器，定期清洁和维护。突然一侧听力下降要尽快就医。",
    },
    {
        "title": "视力下降与跌倒",
        "category": "安全急救",
        "source": "WHO老年人跌倒预防建议及眼科常见病诊疗规范",
        "issuer": "世界卫生组织/国家卫生健康委",
        "reviewed": "2026-12-05",
        "tags": ["视力", "白内障", "青光眼", "跌倒", "照明"],
        "content": "视力下降会增加跌倒和错服药风险。每年查一次视力，白内障、青光眼按医嘱治疗；家中增加夜灯、对比色标识和扶手。突然视物模糊、眼痛、看灯有彩虹圈或视野缺损，要尽快就医，警惕青光眼急性发作。",
    },
    {
        "title": "老年瘙痒与皮肤护理",
        "category": "饮食生活",
        "source": "《老年皮肤病诊疗专家共识》",
        "issuer": "中华医学会皮肤性病学分会",
        "reviewed": "2026-12-05",
        "tags": ["瘙痒", "皮肤干燥", "洗澡", "保湿", "皮疹"],
        "content": "老人皮肤油脂减少，洗澡水过热、频繁用皂会加重瘙痒。建议温水短时间洗澡，少用碱性皂，擦干后立即涂保湿霜。持续瘙痒伴皮疹、黄疸、体重下降或夜间加重，要就医排查皮肤病、肝胆肾疾病和药物因素，不要长期自行用激素药膏。",
    },
    {
        "title": "预立医疗意愿",
        "category": "照护沟通",
        "source": "《安宁疗护实践指南》及《民法典》相关条款",
        "issuer": "国家卫生健康委",
        "reviewed": "2026-12-05",
        "tags": ["预立医疗", "安宁疗护", "抢救", "意愿", "家属"],
        "content": "在老人意识清楚时，可以讨论万一病情恶化希望接受哪些治疗、由谁做医疗决定。把意愿写下来并告知家属和家庭医生，能减少紧急时的分歧。预立医疗意愿不是放弃照护，而是让治疗目标更符合老人意愿；具体法律文书按当地规范办理。",
    },
]


def normalize(text: str) -> str:
    return re.sub(r"[\s，。；：！？、“”‘’（）《》·,.;:!?\"'()\[\]{}]", "", text)


def main() -> int:
    existing = KNOWLEDGE.read_text(encoding="utf-8")
    titles = set(re.findall(r"(?m)^##\s+(.+)$", existing))
    content_hashes = {
        hashlib.sha256(normalize(block).encode("utf-8")).hexdigest()
        for block in re.split(r"(?m)^##\s+", existing)[1:]
    }

    accepted = []
    rejected = []
    for item in ENTRIES:
        title = item["title"].strip()
        missing = [key for key in ("title", "category", "source", "issuer", "reviewed", "tags", "content")
                   if not item.get(key)]
        if missing:
            rejected.append((title, "缺少字段：" + ",".join(missing)))
            continue
        if item["category"] not in ALLOWED_CATEGORIES:
            rejected.append((title, "分类不在允许清单"))
            continue
        try:
            reviewed = datetime.strptime(item["reviewed"], "%Y-%m-%d").date()
        except ValueError:
            rejected.append((title, "复核日期格式错误"))
            continue
        if (TODAY - reviewed).days > MAX_AGE_DAYS:
            rejected.append((title, "复核日期超过两年"))
            continue
        if not (40 <= len(item["content"]) <= 600):
            rejected.append((title, "正文长度不在40-600字"))
            continue
        if len(item["tags"]) < 2:
            rejected.append((title, "标签少于2个"))
            continue
        if any(word in item["content"] for word in FORBIDDEN):
            rejected.append((title, "含违规绝对化表述"))
            continue
        if DOSE_PATTERN.search(item["content"]):
            rejected.append((title, "含具体剂量，需医生审核后入库"))
            continue
        if title in titles:
            rejected.append((title, "标题重复"))
            continue
        digest = hashlib.sha256(normalize(item["content"]).encode("utf-8")).hexdigest()
        if digest in content_hashes:
            rejected.append((title, "正文重复"))
            continue
        titles.add(title)
        content_hashes.add(digest)
        accepted.append(item)

    if accepted:
        blocks = []
        for item in accepted:
            tags = "、".join(item["tags"])
            blocks.append(
                f"## {item['title']}\n"
                f"> 分类：{item['category']} ｜ 来源：{item['source']} ｜ "
                f"发布机构：{item['issuer']} ｜ 复核：{item['reviewed']} ｜ 标签：{tags}\n"
                f"{item['content']}\n"
            )
        with KNOWLEDGE.open("a", encoding="utf-8") as handle:
            handle.write("\n" + "\n".join(blocks))

    manifest = {
        "importedAt": datetime.now().isoformat(timespec="seconds"),
        "knowledgeFile": str(KNOWLEDGE.relative_to(ROOT)).replace("\\", "/"),
        "accepted": len(accepted),
        "rejected": len(rejected),
        "entries": [
            {
                "title": item["title"],
                "category": item["category"],
                "source": item["source"],
                "issuer": item["issuer"],
                "reviewed": item["reviewed"],
                "tags": item["tags"],
                "contentSha256": hashlib.sha256(normalize(item["content"]).encode("utf-8")).hexdigest(),
                "medicalReviewStatus": "pending_clinical_review",
            }
            for item in accepted
        ],
        "rejections": [{"title": title, "reason": reason} for title, reason in rejected],
    }
    MANIFEST.parent.mkdir(parents=True, exist_ok=True)
    MANIFEST.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    print(f"ACCEPTED={len(accepted)} REJECTED={len(rejected)} TOTAL_ENTRIES={len(titles)}")
    for title, reason in rejected:
        print(f"REJECT|{title}|{reason}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())