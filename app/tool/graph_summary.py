"""Print node/edge totals of an SGline graph snapshot, plus the study-grown part.

Usage:
    python app/tool/graph_summary.py docs/evidence/graph-build4.json
"""

import json
import sys


def main():
    path = sys.argv[1]
    with open(path, encoding="utf-8") as handle:
        snapshot = json.load(handle)
    graph = snapshot.get("graph", snapshot)
    nodes = graph["nodes"]
    edges = graph["edges"]
    names = {node["id"]: node.get("displayName") or node["canonicalName"] for node in nodes}
    print(f"file={path}")
    print(f"nodes={len(nodes)} edges={len(edges)}")
    grown = [n for n in nodes if "from_study" in (n.get("domainTags") or [])]
    print(f"from_study_nodes={len(grown)}")
    for node in grown:
        print(f"  node {node['id']} | {names[node['id']]}")
    ai_edges = [e for e in edges if e.get("reviewStatus") == "aiGenerated"]
    print(f"ai_edges={len(ai_edges)}")
    for edge in ai_edges:
        src = names.get(edge["sourceNodeId"], edge["sourceNodeId"])
        dst = names.get(edge["targetNodeId"], edge["targetNodeId"])
        print(f"  edge {src} -> {dst} ({edge['type']})")


if __name__ == "__main__":
    main()
