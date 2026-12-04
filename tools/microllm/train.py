#!/usr/bin/env python3
"""LoRA-tune a small instruct model on data/train.jsonl, merge, and write a Hugging Face folder ready for GGUF conversion.

Base model suggestions (all run on CPU alongside the game once quantised to 4-bit):
  Qwen/Qwen2.5-0.5B-Instruct  (~0.4 GB q4, default)      HuggingFaceTB/SmolLM2-360M-Instruct  (~0.25 GB q4)
Needs a GPU (or patience): pip install torch transformers peft trl datasets
  python3 train.py --base Qwen/Qwen2.5-0.5B-Instruct --data data/train.jsonl --out out/playertwo-intent
Then see README.md for GGUF export and Ollama import.
"""
import argparse
from datasets import load_dataset
from peft import LoraConfig
from trl import SFTConfig, SFTTrainer
import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

ap = argparse.ArgumentParser()
ap.add_argument("--base", default="Qwen/Qwen2.5-0.5B-Instruct"); ap.add_argument("--data", default="data/train.jsonl")
ap.add_argument("--out", default="out/playertwo-intent"); ap.add_argument("--epochs", type=float, default=2)
ap.add_argument("--lr", type=float, default=2e-4); ap.add_argument("--bs", type=int, default=16); ap.add_argument("--rank", type=int, default=16)
a = ap.parse_args()

tok = AutoTokenizer.from_pretrained(a.base)
model = AutoModelForCausalLM.from_pretrained(a.base, torch_dtype=torch.float32)
ds = load_dataset("json", data_files=a.data, split="train")
# Prompt/completion form: loss is computed on the JSON answer only.
ds = ds.map(lambda e: {"prompt": e["messages"][:2], "completion": e["messages"][2:]}, remove_columns=["messages"])
bf16 = torch.cuda.is_available() and torch.cuda.is_bf16_supported()
# a step count: newer transformers dropped warmup_ratio
warmup = int(0.03 * a.epochs * len(ds) / a.bs)
cfg = SFTConfig(output_dir=a.out + "-ckpt", num_train_epochs=a.epochs, per_device_train_batch_size=a.bs, learning_rate=a.lr, lr_scheduler_type="cosine",
                warmup_steps=warmup, logging_steps=25, save_strategy="no", max_length=512, bf16=bf16, fp16=torch.cuda.is_available() and not bf16, report_to=[])
SFTTrainer(model=model, args=cfg, train_dataset=ds, processing_class=tok,
           peft_config=LoraConfig(r=a.rank, lora_alpha=2 * a.rank, lora_dropout=0.05, target_modules="all-linear", task_type="CAUSAL_LM")).train()
merged = model.merge_and_unload() if hasattr(model, "merge_and_unload") else model
merged.save_pretrained(a.out); tok.save_pretrained(a.out)
print("saved", a.out)
