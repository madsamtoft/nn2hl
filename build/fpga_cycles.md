# Execution cycles

## fpga_test_sweep_merged

### denoising_cnn

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | true | 1 | 0 | skipped |
| 2 | true | 1 | 100 | 315795 |
| 4 | true | 1 | 100 | 187912 |
| 8 | true | 1 | 100 | 126951 |
| 16 | true | 1 | 100 | 129933 |
| 32 | true | 1 | 100 | 129375 |
| 1 | true | 0 | 0 | skipped |
| 2 | true | 0 | 100 | 315007 |
| 4 | true | 0 | 100 | 186463 |
| 8 | true | 0 | 100 | 124901 |
| 16 | true | 0 | 100 | 123957 |
| 32 | true | 0 | 100 | error |
| 1 | false | 1 | 100 | 564498 |
| 2 | false | 1 | 100 | 316648 |
| 4 | false | 1 | 100 | 187916 |
| 8 | false | 1 | 100 | 130602 |
| 16 | false | 1 | 100 | 130159 |
| 32 | false | 1 | 100 | error |
| 1 | false | 0 | 100 | 564498 |
| 2 | false | 0 | 100 | 315009 |
| 4 | false | 0 | 100 | 186467 |
| 8 | false | 0 | 100 | 124909 |
| 16 | false | 0 | 100 | error |
| 32 | false | 0 | 100 | error |

### gan

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | true | 1 | 0 | skipped |
| 2 | true | 1 | 100 | 1341140 |
| 4 | true | 1 | 100 | 670604 |
| 8 | true | 1 | 100 | 335332 |
| 16 | true | 1 | 100 | error |
| 32 | true | 1 | 100 | error |
| 1 | true | 0 | 0 | skipped |
| 2 | true | 0 | 100 | 1341140 |
| 4 | true | 0 | 100 | 670596 |
| 8 | true | 0 | 100 | 335324 |
| 16 | true | 0 | 100 | error |
| 32 | true | 0 | 100 | error |
| 1 | false | 1 | 100 | 2682192 |
| 2 | false | 1 | 100 | 1341148 |
| 4 | false | 1 | 100 | 670604 |
| 8 | false | 1 | 100 | 335336 |
| 16 | false | 1 | 100 | error |
| 32 | false | 1 | 100 | error |
| 1 | false | 0 | 100 | 2682192 |
| 2 | false | 0 | 100 | 1341140 |
| 4 | false | 0 | 100 | 670596 |
| 8 | false | 0 | 100 | 335324 |
| 16 | false | 0 | 100 | error |
| 32 | false | 0 | 100 | error |

### mlp

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | true | 1 | 0 | skipped |
| 2 | true | 1 | 100 | 242814 |
| 4 | true | 1 | 100 | 121506 |
| 8 | true | 1 | 100 | 60848 |
| 16 | true | 1 | 100 | 30474 |
| 32 | true | 1 | 100 | 17231 |
| 1 | true | 0 | 0 | skipped |
| 2 | true | 0 | 100 | 242814 |
| 4 | true | 0 | 100 | 121498 |
| 8 | true | 0 | 100 | 60840 |
| 16 | true | 0 | 100 | 30446 |
| 32 | true | 0 | 100 | error |
| 1 | false | 1 | 100 | 485540 |
| 2 | false | 1 | 100 | 242822 |
| 4 | false | 1 | 100 | 121506 |
| 8 | false | 1 | 100 | 60852 |
| 16 | false | 1 | 100 | 30478 |
| 32 | false | 1 | 100 | error |
| 1 | false | 0 | 100 | 485540 |
| 2 | false | 0 | 100 | 242814 |
| 4 | false | 0 | 100 | 121498 |
| 8 | false | 0 | 100 | 60840 |
| 16 | false | 0 | 100 | 30446 |
| 32 | false | 0 | 100 | error |

### mnist

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | true | 1 | 0 | skipped |
| 2 | true | 1 | 100 | 2346865 |
| 4 | true | 1 | 100 | 1174083 |
| 8 | true | 1 | 100 | 587813 |
| 16 | true | 1 | 100 | 305870 |
| 32 | true | 1 | 100 | 169988 |
| 1 | true | 0 | 0 | skipped |
| 2 | true | 0 | 100 | 2346862 |
| 4 | true | 0 | 100 | 1174000 |
| 8 | true | 0 | 100 | 587541 |
| 16 | true | 0 | 100 | 294210 |
| 32 | true | 0 | 100 | error |
| 1 | false | 1 | 100 | 4701000 |
| 2 | false | 1 | 100 | 2351703 |
| 4 | false | 1 | 100 | 1174311 |
| 8 | false | 1 | 100 | 606980 |
| 16 | false | 1 | 100 | 331679 |
| 32 | false | 1 | 100 | error |
| 1 | false | 0 | 100 | 4701000 |
| 2 | false | 0 | 100 | 2346866 |
| 4 | false | 0 | 100 | 1174004 |
| 8 | false | 0 | 100 | 587545 |
| 16 | false | 0 | 100 | error |
| 32 | false | 0 | 100 | error |

### simple_mnist

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | true | 1 | 0 | skipped |
| 2 | true | 1 | 100 | 78514 |
| 4 | true | 1 | 100 | 44899 |
| 8 | true | 1 | 100 | 28737 |
| 16 | true | 1 | 100 | 21037 |
| 32 | true | 1 | 100 | 22393 |
| 1 | true | 0 | 0 | skipped |
| 2 | true | 0 | 100 | 78513 |
| 4 | true | 0 | 100 | 44839 |
| 8 | true | 0 | 100 | 28705 |
| 16 | true | 0 | 100 | 17835 |
| 32 | true | 0 | 100 | error |
| 1 | false | 1 | 100 | 156862 |
| 2 | false | 1 | 100 | 78530 |
| 4 | false | 1 | 100 | 44901 |
| 8 | false | 1 | 100 | 31850 |
| 16 | false | 1 | 100 | 21041 |
| 32 | false | 1 | 100 | 19310 |
| 1 | false | 0 | 100 | 156862 |
| 2 | false | 0 | 100 | 78514 |
| 4 | false | 0 | 100 | 44841 |
| 8 | false | 0 | 100 | 28709 |
| 16 | false | 0 | 100 | 17835 |
| 32 | false | 0 | 100 | error |

### small_resnet

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | true | 1 | 0 | skipped |
| 2 | true | 1 | 100 | 4720093 |
| 4 | true | 1 | 100 | 2365139 |
| 8 | true | 1 | 100 | 1187161 |
| 16 | true | 1 | 100 | 607396 |
| 32 | true | 1 | 100 | error |
| 1 | true | 0 | 0 | skipped |
| 2 | true | 0 | 100 | 4720076 |
| 4 | true | 0 | 100 | 2364288 |
| 8 | true | 0 | 100 | 1186639 |
| 16 | true | 0 | 100 | error |
| 32 | true | 0 | 100 | error |
| 1 | false | 1 | 100 | 9430041 |
| 2 | false | 1 | 100 | 4724303 |
| 4 | false | 1 | 100 | 2365171 |
| 8 | false | 1 | 100 | error |
| 16 | false | 1 | 100 | error |
| 32 | false | 1 | 100 | error |
| 1 | false | 0 | 100 | 9430041 |
| 2 | false | 0 | 100 | 4720116 |
| 4 | false | 0 | 100 | 2364336 |
| 8 | false | 0 | 100 | 1186666 |
| 16 | false | 0 | 100 | error |
| 32 | false | 0 | 100 | error |
